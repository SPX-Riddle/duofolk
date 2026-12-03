import { endpoints } from './endpoints';
import { config, validateLimits, validTimeZone } from '../config';
import { errors, product } from './protocol/constants';
import type { ProtocolFrame, WebInboxEventData, WebSyncInbox, WebWelcome } from './protocol/web';
import { validateWebFrame, validateConnectionWsTicketsData } from './protocol/validators';
import { ApiClient, ApiError } from './api';
import { SessionScope } from './session';
import { parseUtc } from './time';

export type ConnectionStatus =
  | 'stopped'
  | 'connecting'
  | 'syncing'
  | 'ready'
  | 'reconnecting'
  | 'replaced'
  | 'expired'
  | 'banned'
  | 'upgrade';
export type ConnectionSnapshot = { status: ConnectionStatus; showReconnecting: boolean };
type Timer = ReturnType<typeof setTimeout>;
type Pending = {
  resolve: (frame: ProtocolFrame) => void;
  reject: (error: Error) => void;
  timer: Timer;
  expected: ProtocolFrame['type'];
};
type Hooks = {
  state: (state: ConnectionSnapshot) => void;
  frame: (frame: ProtocolFrame) => void;
  welcome: (data: WebWelcome['data']) => void;
  /** Applies one inbox event; `replay` marks a number the server reused after losing recent writes. */
  event: (event: WebInboxEventData, replay: boolean) => void;
  /** Reloads the conversation list and the open conversation over HTTP and continues from `inboxSeq`. */
  reset: (inboxSeq: string) => Promise<void>;
  /** Loads what a freshly opened page needs over HTTP, once, after its first welcome. */
  load: () => Promise<void>;
  reconnected?: () => void;
  /** A pong arrived: the server checked this connection's account again. */
  pong?: () => void;
};
/** Kinds that merge by their own versions, so a reused number can still be applied. */
const REPLAY_KINDS = new Set(['messageCreated', 'messageUpdated', 'turnUpdated', 'read']);
function websocketUrl(path: string): string {
  if (config.wsBaseUrl) return `${config.wsBaseUrl}${path}`;
  return `${window.location.protocol === 'https:' ? 'wss:' : 'ws:'}//${window.location.host}${config.basePath}${path}`;
}
export function parseWebFrame(raw: string): ProtocolFrame {
  if (new TextEncoder().encode(raw).byteLength > config.limits.maxFrameBytes)
    throw new Error('Frame exceeds protocol limit');
  const frame: unknown = JSON.parse(raw);
  if (!validateWebFrame(frame)) throw new Error('Invalid protocol frame');
  // Schema generation preserves the discriminant; timestamps additionally require real calendar dates.
  const checkTimes = (value: unknown): void => {
    if (!value || typeof value !== 'object') return;
    for (const [key, child] of Object.entries(value)) {
      if ((key.endsWith('At') || key === 'serverTime') && typeof child === 'string')
        parseUtc(child);
      else if (child && typeof child === 'object') checkTimes(child);
    }
  };
  checkTimes(frame);
  return frame;
}
export function reconnectDelay(attempt: number, code: number, random = Math.random): number {
  return code === 4010
    ? random() * 5000
    : Math.min(60000, 500 * 2 ** Math.min(attempt, 7) * (1 + random()));
}
/** Backoff before the pull is tried again after a timeout; the third failure in a row reconnects. */
const SYNC_RETRY_DELAYS = [1000, 2000];
class SyncTimeout extends Error {
  constructor() {
    super('Synchronization timed out');
  }
}
/** A pull that failed for a reason the next attempt may not hit: a timeout, or the server
 * answering UNAVAILABLE because a dependency of its own is down (09 §5.8 item 3). */
function isRetryablePull(error: unknown): boolean {
  return (
    error instanceof SyncTimeout || (error instanceof ApiError && error.code === errors.UNAVAILABLE)
  );
}
export class WebSocketClient {
  private socket?: WebSocket;
  private generation = -1;
  private attempt = 0;
  private showReconnecting = false;
  private serial = 0;
  private stopped = true;
  private status: ConnectionStatus = 'stopped';
  private reconnectTimer?: Timer;
  private hintTimer?: Timer;
  private heartbeatTimer?: ReturnType<typeof setInterval>;
  private handshakeTimer?: Timer;
  private lastFrame = 0;
  private pending = new Map<string, Pending>();
  private welcomeData?: WebWelcome['data'];
  /** The newest event number this page applied; undefined until the first welcome. */
  private inbox?: string;
  /** Pushes that arrived before the first load finished or out of order, keyed by number. */
  private buffer = new Map<string, WebInboxEventData>();
  private catchingUp = false;
  /** Pulls that timed out in a row; the third one reconnects, a successful pull resets it. */
  private syncFailures = 0;
  /** False until the first list load succeeded; a page that never finished starts over. */
  private bootstrapped = false;
  private onVisibility = () => {
    // A tab that returns to the foreground pulls whatever it missed while it was away.
    if (document.visibilityState === 'visible' && this.ready) void this.catchUp();
  };
  constructor(
    private readonly api: ApiClient,
    private readonly scope: SessionScope,
    private readonly hooks: Hooks,
    private readonly openSocket = (url: string) => new WebSocket(url),
    private readonly random = Math.random,
  ) {}
  start() {
    this.stop();
    if (this.scope.store.getState().status !== 'authenticated') return;
    this.stopped = false;
    this.generation = this.scope.generation;
    this.attempt = 0;
    this.inbox = undefined;
    this.bootstrapped = false;
    this.syncFailures = 0;
    this.buffer.clear();
    document.addEventListener('visibilitychange', this.onVisibility);
    void this.connect();
  }
  stop() {
    this.stopped = true;
    ++this.serial;
    document.removeEventListener('visibilitychange', this.onVisibility);
    this.clearTimers();
    this.disposeSocket();
    this.update('stopped');
  }
  wake() {
    if (this.stopped || !this.scope.current(this.generation)) return;
    if (this.status === 'reconnecting') {
      clearTimeout(this.reconnectTimer);
      void this.connect();
    }
  }
  offline() {
    if (this.stopped) return;
    this.retry(1006);
    clearTimeout(this.reconnectTimer);
  }
  get ready() {
    return (
      !this.stopped &&
      this.status === 'ready' &&
      this.scope.current(this.generation) &&
      this.socket?.readyState === WebSocket.OPEN
    );
  }
  send(frame: ProtocolFrame) {
    if (!this.ready) throw new Error('Connection is not ready');
    this.socket!.send(JSON.stringify(frame));
  }
  /** Pings now, outside the heartbeat; the server checks the account for a ping as for any frame. */
  probe() {
    if (this.ready) this.socket!.send(JSON.stringify({ type: 'ping', data: {} }));
  }
  request(frame: WebSyncInbox, expected: 'inboxSynced'): Promise<ProtocolFrame> {
    if (
      this.stopped ||
      !this.scope.current(this.generation) ||
      !['syncing', 'ready'].includes(this.status) ||
      this.socket?.readyState !== WebSocket.OPEN
    )
      return Promise.reject(new Error('Connection is not authenticated'));
    if (this.pending.has(frame.id)) return Promise.reject(new Error('Duplicate frame ID'));
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(frame.id);
        reject(new SyncTimeout());
      }, 10000);
      this.pending.set(frame.id, { resolve, reject, timer, expected });
      try {
        this.socket!.send(JSON.stringify(frame));
      } catch (error) {
        clearTimeout(timer);
        this.pending.delete(frame.id);
        reject(error instanceof Error ? error : new Error(String(error)));
      }
    });
  }
  private async connect() {
    if (this.stopped || !this.scope.current(this.generation)) return;
    if (!navigator.onLine) {
      this.offline();
      return;
    }
    const serial = ++this.serial;
    this.clearTransportTimers();
    this.disposeSocket();
    this.update(this.attempt ? 'reconnecting' : 'connecting');
    this.showHintLater();
    try {
      const ticket = await this.api.request(endpoints.wsTickets, {
        method: 'POST',
        body: { channel: 'web' },
        validate: validateConnectionWsTicketsData,
      });
      if (!this.current(serial)) return;
      const socket = this.openSocket(
        websocketUrl(`/ws/web/v1?ticket=${encodeURIComponent(ticket.ticket)}`),
      );
      this.socket = socket;
      this.handshakeTimer = setTimeout(() => {
        if (this.current(serial)) this.retry(1006);
      }, 10000);
      socket.onopen = () => {
        if (!this.current(serial)) return;
        socket.send(
          JSON.stringify({
            type: 'hello',
            data: {
              protocol: product.protocol,
              client: { name: product.product + '-web', version: config.version },
              // Only a page that caught up once resumes from its number; a fresh page starts over.
              ...(this.bootstrapped && this.inbox !== undefined ? { inboxSeq: this.inbox } : {}),
            },
          }),
        );
      };
      socket.onmessage = (event) => {
        if (this.current(serial)) void this.receive(serial, event.data);
      };
      socket.onclose = (event) => {
        if (this.current(serial)) this.closed(event.code);
      };
      socket.onerror = () => {
        if (this.current(serial)) this.retry(1006);
      };
    } catch (error) {
      if (!this.current(serial)) return;
      if (
        error instanceof ApiError &&
        [errors.AUTH_REQUIRED, errors.CREDENTIAL_INVALID].some((n) => n === error.code)
      )
        this.terminal('expired');
      else this.retry(1006);
    }
  }
  private async receive(serial: number, raw: unknown) {
    let frame: ProtocolFrame;
    try {
      if (typeof raw !== 'string') throw new Error('Text frames required');
      frame = parseWebFrame(raw);
    } catch (error) {
      // A frame that does not parse is dropped; the connection itself is fine.
      console.warn('[ws] dropped a frame that failed to parse', error);
      return;
    }
    this.lastFrame = Date.now();
    if (frame.type === 'authExpired') {
      this.closed(frame.data.reason === 'accountBanned' ? 4005 : 4003);
      return;
    }
    if (frame.type === 'welcome') {
      if (this.welcomeData || !['connecting', 'reconnecting'].includes(this.status)) {
        console.warn('[ws] dropped an unexpected welcome');
        return;
      }
      if (frame.data.protocol !== product.protocol) {
        this.terminal('upgrade');
        return;
      }
      try {
        validateLimits(frame.data.limits);
        if (!validTimeZone(frame.data.time.displayTimeZone))
          throw new Error('Invalid server time zone');
      } catch {
        // The server's welcome is unusable; another connection gets another one.
        this.retry(1006);
        return;
      }
      this.welcomeData = frame.data;
      clearTimeout(this.handshakeTimer);
      this.hooks.welcome(frame.data);
      this.startHeartbeat(frame.data);
      await this.resume(frame.data.inboxSeq);
      if (!this.current(serial)) return;
      clearTimeout(this.hintTimer);
      this.hintTimer = undefined;
      this.attempt = 0;
      this.update('ready');
      this.hooks.reconnected?.();
      return;
    }
    if (frame.type === 'inboxEvent') {
      this.applyEvent(frame.data);
      return;
    }
    if (frame.type === 'pong') {
      if (this.inbox !== undefined) {
        const server = BigInt(frame.data.inboxSeq);
        if (server < BigInt(this.inbox)) void this.reloadFrom(frame.data.inboxSeq);
        else if (server > BigInt(this.inbox) && !this.catchingUp) void this.catchUp();
      }
      this.hooks.pong?.();
      return;
    }
    if (
      frame.type === 'error' &&
      [errors.AUTH_REQUIRED, errors.CREDENTIAL_INVALID, errors.ACCOUNT_BANNED].some(
        (code) => code === frame.data.code,
      )
    ) {
      this.closed(frame.data.code === errors.ACCOUNT_BANNED ? 4005 : 4003);
      return;
    }
    const pending = frame.replyTo ? this.pending.get(frame.replyTo) : undefined;
    if (pending && (frame.type === pending.expected || frame.type === 'error')) {
      clearTimeout(pending.timer);
      this.pending.delete(frame.replyTo!);
      if (frame.type === 'error') pending.reject(new ApiError(200, frame.data.code, frame.data));
      else pending.resolve(frame);
    }
    // Applying a frame is the page's business: a failure there is logged, not a disconnect.
    try {
      this.hooks.frame(frame);
    } catch (error) {
      console.warn('[ws] a frame could not be applied', error);
    }
  }
  /** Catches up after a welcome: a fresh page loads over HTTP, a reconnecting one pulls its gap. */
  private async resume(serverSeq: string) {
    const serial = this.serial;
    try {
      if (!this.bootstrapped) {
        // A page that just opened starts from the server number and loads over HTTP.
        this.inbox = serverSeq;
        this.update('syncing');
        await this.hooks.load();
        if (!this.current(serial)) return;
        this.bootstrapped = true;
        this.drainBuffer();
        if (this.buffer.size) void this.catchUp();
      } else if (this.inbox === undefined || BigInt(serverSeq) < BigInt(this.inbox)) {
        await this.reloadFrom(serverSeq);
        if (!this.current(serial)) return;
      } else if (BigInt(serverSeq) > BigInt(this.inbox)) {
        this.update('syncing');
        await this.catchUp();
        if (!this.current(serial)) return;
      }
    } catch {
      // The first HTTP load failed: nothing short of a new connection repeats it.
      if (this.current(serial)) this.retry(1006);
    }
  }
  /** Numbers one inbox event against the local one and applies, buffers or replays it. */
  private applyEvent(event: WebInboxEventData) {
    if (this.inbox === undefined) return;
    if (!this.bootstrapped) {
      // The first HTTP load is under way; applying now would race the list and room it returns.
      this.buffer.set(event.inboxSeq, event);
      return;
    }
    const seq = BigInt(event.inboxSeq);
    const local = BigInt(this.inbox);
    if (seq === local + 1n) {
      this.inbox = event.inboxSeq;
      this.deliver(event, false);
      this.drainBuffer();
    } else if (seq > local + 1n) {
      this.buffer.set(event.inboxSeq, event);
      void this.catchUp();
    } else {
      // The server lost recent writes and reuses numbers: merge what carries its own version.
      this.buffer.delete(event.inboxSeq);
      if (REPLAY_KINDS.has(event.kind)) this.deliver(event, true);
    }
  }
  /** Hands one event to the page; a failure in the page is logged and the number still advances. */
  private deliver(event: WebInboxEventData, replay: boolean) {
    try {
      this.hooks.event(event, replay);
    } catch (error) {
      console.warn('[ws] an inbox event could not be applied', error);
    }
  }
  private drainBuffer() {
    for (;;) {
      if (this.inbox === undefined) return;
      const local = BigInt(this.inbox);
      for (const seq of this.buffer.keys()) if (BigInt(seq) <= local) this.buffer.delete(seq);
      const next = this.buffer.get((local + 1n).toString());
      if (!next) return;
      this.buffer.delete(next.inboxSeq);
      this.inbox = next.inboxSeq;
      this.deliver(next, false);
    }
  }
  /** Pulls every event after the local number, page by page, until the stream is exhausted. */
  private async catchUp() {
    if (
      this.catchingUp ||
      !this.bootstrapped ||
      this.inbox === undefined ||
      !['syncing', 'ready'].includes(this.status) ||
      this.socket?.readyState !== WebSocket.OPEN
    )
      return;
    this.catchingUp = true;
    const serial = this.serial;
    try {
      for (;;) {
        let reply: ProtocolFrame;
        try {
          reply = await this.request(
            {
              type: 'syncInbox',
              id: crypto.randomUUID(),
              data: { afterSeq: this.inbox, limit: 200 },
            },
            'inboxSynced',
          );
        } catch (error) {
          if (!this.current(serial)) return;
          if (isRetryablePull(error)) {
            // The server is slow or its dependencies are down, not gone: wait and pull again,
            // and only reconnect after three such failures in a row.
            this.syncFailures++;
            if (this.syncFailures > SYNC_RETRY_DELAYS.length) {
              this.retry(1006);
              return;
            }
            this.scheduleCatchUp(serial, SYNC_RETRY_DELAYS[this.syncFailures - 1]);
          } else this.retry(1006);
          return;
        }
        if (!this.current(serial) || reply.type !== 'inboxSynced') return;
        this.syncFailures = 0;
        if (reply.data.resetRequired) {
          await this.reloadFrom(reply.data.inboxSeq);
          return;
        }
        // The pages cover every number up to the stream top, so a buffered push inside that
        // range is the same event arriving twice; the pulled version is the one to apply.
        const top = BigInt(reply.data.inboxSeq);
        for (const seq of this.buffer.keys()) if (BigInt(seq) <= top) this.buffer.delete(seq);
        const before = this.inbox;
        for (const event of reply.data.events) this.applyEvent(event);
        this.drainBuffer();
        const caughtUp =
          !reply.data.hasMore &&
          (this.inbox === undefined || BigInt(this.inbox) >= BigInt(reply.data.inboxSeq));
        if (caughtUp) {
          if (this.status === 'syncing') this.update('ready');
          return;
        }
        // A page that leaves the local number behind the stream top would be requested
        // forever; rebuild what the page shows from HTTP instead.
        if (
          before !== undefined &&
          this.inbox !== undefined &&
          BigInt(this.inbox) < top &&
          BigInt(this.inbox) === BigInt(before)
        ) {
          await this.reloadFrom(reply.data.inboxSeq);
          return;
        }
      }
    } finally {
      this.catchingUp = false;
    }
  }
  /** Pulls again after a timed-out pull, unless the connection changed in the meantime. */
  private scheduleCatchUp(serial: number, delay: number) {
    setTimeout(() => {
      if (this.current(serial)) void this.catchUp();
    }, delay);
  }
  /** The stream no longer reaches the local number: reload over HTTP and continue from the server. */
  private async reloadFrom(inboxSeq: string) {
    this.buffer.clear();
    this.inbox = inboxSeq;
    this.update('syncing');
    try {
      await this.hooks.reset(inboxSeq);
      if (!this.stopped && this.scope.current(this.generation) && ['syncing'].includes(this.status))
        this.update('ready');
    } catch {
      this.retry(1006);
    }
  }
  private startHeartbeat(data: WebWelcome['data']) {
    let nextPing = Date.now() + data.limits.pingIntervalSeconds * 1000;
    this.heartbeatTimer = setInterval(() => {
      if (Date.now() - this.lastFrame >= data.limits.idleTimeoutSeconds * 1000) {
        this.retry(1006);
        return;
      }
      if (Date.now() >= nextPing && this.socket?.readyState === WebSocket.OPEN) {
        this.socket.send(JSON.stringify({ type: 'ping', data: {} }));
        nextPing = Date.now() + data.limits.pingIntervalSeconds * 1000;
      }
    }, 1000);
  }
  private closed(code: number) {
    if (code === 4002) this.terminal('replaced');
    else if (code === 4004) this.terminal('upgrade');
    else if (code === 4003 || code === 4005) {
      this.terminal(code === 4005 ? 'banned' : 'expired');
      this.scope.invalidate(
        this.generation,
        code === 4005 ? errors.ACCOUNT_BANNED : errors.AUTH_REQUIRED,
      );
    } else this.retry(code);
  }
  private terminal(status: ConnectionStatus) {
    this.stop();
    this.update(status);
  }
  private retry(code: number) {
    if (this.stopped || !this.scope.current(this.generation)) return;
    ++this.serial;
    this.clearTransportTimers();
    this.disposeSocket();
    clearTimeout(this.reconnectTimer);
    this.syncFailures = 0;
    this.update('reconnecting');
    this.showHintLater();
    this.reconnectTimer = setTimeout(
      () => {
        void this.connect();
      },
      reconnectDelay(this.attempt++, code, this.random),
    );
  }
  private current(serial: number) {
    return !this.stopped && this.serial === serial && this.scope.current(this.generation);
  }
  private showHintLater() {
    if (this.hintTimer) return;
    this.hintTimer = setTimeout(() => {
      this.hintTimer = undefined;
      if (['connecting', 'reconnecting', 'syncing'].includes(this.status)) {
        this.showReconnecting = true;
        this.hooks.state({ status: this.status, showReconnecting: true });
      }
    }, 3000);
  }
  private update(status: ConnectionStatus) {
    this.status = status;
    if (['ready', 'stopped', 'replaced', 'expired', 'banned', 'upgrade'].includes(status))
      this.showReconnecting = false;
    this.hooks.state({ status, showReconnecting: this.showReconnecting });
  }
  private clearTransportTimers() {
    clearInterval(this.heartbeatTimer);
    clearTimeout(this.handshakeTimer);
    this.welcomeData = undefined;
  }
  private clearTimers() {
    this.clearTransportTimers();
    clearTimeout(this.reconnectTimer);
    clearTimeout(this.hintTimer);
    this.hintTimer = undefined;
  }
  private disposeSocket() {
    if (this.socket) {
      this.socket.onclose = null;
      this.socket.onopen = null;
      this.socket.onmessage = null;
      this.socket.onerror = null;
      this.socket.close(1000, 'replaced');
      this.socket = undefined;
    }
    for (const pending of this.pending.values()) {
      clearTimeout(pending.timer);
      pending.reject(new Error('Connection closed before confirmation'));
    }
    this.pending.clear();
  }
}
