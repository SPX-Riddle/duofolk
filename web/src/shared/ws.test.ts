import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { readFileSync, readdirSync } from 'node:fs';
import { resolve } from 'node:path';
import { WebSocketClient, parseWebFrame, reconnectDelay, type ConnectionSnapshot } from './ws';
import { SessionScope } from './session';
import { ApiClient } from './api';
import { alice, deferred } from '../test/fixtures';
import { errors } from './protocol/constants';
import type { WebInboxEventData, WebWelcome } from './protocol/web';
const examples = resolve(process.cwd(), 'src/test/protocol/web/v1');
const frameType = (raw: string) => (JSON.parse(raw) as { type: string }).type;
const welcome = JSON.parse(readFileSync(resolve(examples, 'welcome.json'), 'utf8')) as WebWelcome;
class Socket {
  readyState = 0;
  onopen: (() => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onclose: ((event: { code: number }) => void) | null = null;
  onerror: (() => void) | null = null;
  sent: string[] = [];
  send(text: string) {
    if (this.readyState !== 1) throw new Error('Closed');
    this.sent.push(text);
  }
  close() {
    this.readyState = 3;
  }
  open() {
    this.readyState = 1;
    this.onopen?.();
  }
  receive(frame: unknown) {
    this.onmessage?.({ data: JSON.stringify(frame) });
  }
  disconnect(code: number) {
    this.readyState = 3;
    this.onclose?.({ code });
  }
  /** Replies to the one open syncInbox request with the given data. */
  reply(data: Record<string, unknown>) {
    const request = this.sent
      .map((raw) => JSON.parse(raw) as { type: string; id?: string })
      .filter((frame) => frame.type === 'syncInbox')
      .at(-1)!;
    this.receive({ type: 'inboxSynced', replyTo: request.id, data });
  }
  inboxRequests() {
    return this.sent
      .map((raw) => JSON.parse(raw) as { type: string; data?: { afterSeq?: string } })
      .filter((frame) => frame.type === 'syncInbox')
      .map((frame) => frame.data!.afterSeq!);
  }
}
const event = (inboxSeq: string, kind: string, extra: Record<string, unknown> = {}) =>
  ({
    inboxSeq,
    kind,
    conversationId: '4201',
    ...extra,
  }) as WebInboxEventData;
function setup() {
  const scope = new SessionScope();
  scope.accept(0, alice);
  const api = new ApiClient(scope);
  const request = vi.spyOn(api, 'request').mockResolvedValue({
    ticket: 'dft_test',
    url: 'ws://localhost/ws/web/v1',
    expiresAt: '2026-11-04 10:00:00',
  });
  const sockets: Socket[] = [];
  const hooks = {
    state: vi.fn<(state: ConnectionSnapshot) => void>(),
    frame: vi.fn(),
    welcome: vi.fn(),
    event: vi.fn<(event: WebInboxEventData, replay: boolean) => void>(),
    reset: vi.fn(async () => {}),
    load: vi.fn(async () => {}),
    reconnected: vi.fn(),
  };
  const ws = new WebSocketClient(
    api,
    scope,
    hooks,
    () => {
      const socket = new Socket();
      sockets.push(socket);
      return socket as unknown as WebSocket;
    },
    () => 0.5,
  );
  scope.onClear(() => ws.stop());
  const ready = async () => {
    ws.start();
    await vi.advanceTimersByTimeAsync(0);
    sockets.at(-1)!.open();
    sockets.at(-1)!.receive(welcome);
    await vi.advanceTimersByTimeAsync(0);
  };
  return { scope, api, request, sockets, hooks, ws, ready };
}
beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());
describe('web protocol parsing', () => {
  for (const filename of readdirSync(examples).filter((name) => name.endsWith('.json')))
    it(`parses the protocol fixture ${filename}`, () => {
      const raw = readFileSync(resolve(examples, filename), 'utf8');
      expect(parseWebFrame(raw)).toEqual(JSON.parse(raw));
    });
  it('rejects malformed frames and impossible calendar timestamps', () => {
    expect(() => parseWebFrame('{"type":"inboxEvent","data":{}}')).toThrow();
    expect(() => parseWebFrame('{"type":"madeUp","data":{}}')).toThrow();
    expect(() =>
      parseWebFrame(
        JSON.stringify({
          ...welcome,
          data: {
            ...welcome.data,
            time: { ...welcome.data.time, serverTime: '2026-02-29 12:00:00' },
          },
        }),
      ),
    ).toThrow();
  });
});
describe('connection lifecycle', () => {
  it('does not acquire a ticket without an authenticated identity', async () => {
    const t = setup();
    t.scope.invalidate(t.scope.generation);
    t.ws.start();
    await vi.advanceTimersByTimeAsync(0);
    expect(t.request).not.toHaveBeenCalled();
    expect(t.ws.ready).toBe(false);
  });
  it('opens with a hello without a number and loads over HTTP once', async () => {
    const t = setup();
    await t.ready();
    const hello = JSON.parse(t.sockets[0].sent[0]) as { data: Record<string, unknown> };
    expect(hello.data.inboxSeq).toBeUndefined();
    expect(t.hooks.load).toHaveBeenCalledTimes(1);
    expect(t.hooks.frame).not.toHaveBeenCalled();
    expect(t.ws.ready).toBe(true);
    t.ws.stop();
  });
  it('blocks sends immediately on disconnect and waits three seconds before the hint', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].disconnect(1006);
    expect(t.ws.ready).toBe(false);
    expect(() => t.ws.send({ type: 'ping', data: {} })).toThrow();
    expect(t.hooks.state.mock.lastCall?.[0].showReconnecting).toBe(false);
    await vi.advanceTimersByTimeAsync(3000);
    expect(t.hooks.state.mock.lastCall?.[0].showReconnecting).toBe(true);
    t.ws.stop();
  });
  it('uses bounded exponential backoff and shutdown jitter', () => {
    expect(reconnectDelay(0, 1006, () => 0)).toBe(500);
    expect(reconnectDelay(0, 1006, () => 1)).toBe(1000);
    expect(reconnectDelay(1, 1006, () => 0.5)).toBe(1500);
    expect(reconnectDelay(100, 1006, () => 1)).toBe(60000);
    expect(reconnectDelay(10, 4010, () => 0.5)).toBe(2500);
  });
  it.each([4001, 4010, 1006])('reacquires a ticket after close %s', async (code) => {
    const t = setup();
    await t.ready();
    t.sockets[0].disconnect(code);
    await vi.advanceTimersByTimeAsync(5000);
    expect(t.request).toHaveBeenCalledTimes(2);
    expect(t.sockets).toHaveLength(2);
    t.ws.stop();
  });
  it.each([
    [4002, 'replaced'],
    [4004, 'upgrade'],
  ])('does not reconnect automatically for %s', async (code, status) => {
    const t = setup();
    await t.ready();
    t.sockets[0].disconnect(Number(code));
    await vi.advanceTimersByTimeAsync(10000);
    expect(t.request).toHaveBeenCalledTimes(1);
    expect(t.hooks.state.mock.lastCall?.[0].status).toBe(status);
    t.ws.stop();
  });
  it.each([4003, 4005])('expires only the matching generation for close %s', async (code) => {
    const t = setup();
    await t.ready();
    t.sockets[0].disconnect(code);
    expect(t.scope.store.getState().status).toBe('anonymous');
    await vi.advanceTimersByTimeAsync(10000);
    expect(t.request).toHaveBeenCalledTimes(1);
  });
  it('ignores late old connection callbacks after new login', async () => {
    const t = setup();
    await t.ready();
    const lateClose = t.sockets[0].onclose;
    const lateMessage = t.sockets[0].onmessage;
    t.scope.accept(t.scope.begin(), alice);
    await t.ready();
    lateClose?.({ code: 4003 });
    lateMessage?.({
      data: JSON.stringify({ type: 'authExpired', data: { reason: 'accountBanned' } }),
    });
    expect(t.scope.store.getState().status).toBe('authenticated');
    expect(t.ws.ready).toBe(true);
    t.ws.stop();
  });
  it('does not open a socket after a late ticket from a stopped attempt', async () => {
    const t = setup();
    const response = deferred<unknown>();
    t.request.mockReturnValueOnce(response.promise);
    t.ws.start();
    t.ws.stop();
    response.resolve({ ticket: 'dft_old' });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets).toHaveLength(0);
  });
  it('sends pings at 30 seconds and reconnects after 75 seconds without frames', async () => {
    const t = setup();
    await t.ready();
    await vi.advanceTimersByTimeAsync(29999);
    expect(t.sockets[0].sent).toHaveLength(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(frameType(t.sockets[0].sent[1])).toBe('ping');
    await vi.advanceTimersByTimeAsync(45000);
    expect(t.ws.ready).toBe(false);
    expect(t.sockets[0].readyState).toBe(3);
    t.ws.stop();
  });
  it('runs no timed synchronization while the page idles', async () => {
    const t = setup();
    await t.ready();
    await vi.advanceTimersByTimeAsync(70000);
    expect(t.sockets[0].inboxRequests()).toHaveLength(0);
    expect(t.hooks.load).toHaveBeenCalledTimes(1);
    // Only the hello and the heartbeat pings went out.
    expect(t.sockets[0].sent.map((raw) => frameType(raw))).toEqual(['hello', 'ping', 'ping']);
    t.ws.stop();
  });
  it('pulls once when the tab returns to the foreground', async () => {
    const t = setup();
    await t.ready();
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    document.dispatchEvent(new Event('visibilitychange'));
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets[0].inboxRequests()).toEqual(['41']);
    t.sockets[0].reply({ inboxSeq: '41', events: [], hasMore: false, resetRequired: false });
    await vi.advanceTimersByTimeAsync(0);
    document.dispatchEvent(new Event('visibilitychange'));
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets[0].inboxRequests()).toHaveLength(2);
    t.ws.stop();
  });
});
describe('inbox numbering', () => {
  it('applies the next number, buffers a gap and applies the pulled pages in order', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('42', 'messageCreated') });
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'turnUpdated') });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event).toHaveBeenCalledTimes(1);
    expect(t.sockets[0].inboxRequests()).toEqual(['42']);
    t.sockets[0].reply({
      inboxSeq: '44',
      hasMore: false,
      resetRequired: false,
      events: [event('43', 'read', { readSeq: '87' }), event('44', 'turnUpdated')],
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event.mock.calls.map(([e]) => e.inboxSeq)).toEqual(['42', '43', '44']);
    expect(t.hooks.event.mock.calls.map(([, replay]) => replay)).toEqual([false, false, false]);
    t.ws.stop();
  });
  it('pages through hasMore replies until the stream is exhausted', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    t.sockets[0].reply({
      inboxSeq: '44',
      hasMore: true,
      resetRequired: false,
      events: [event('42', 'messageCreated')],
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets[0].inboxRequests()).toEqual(['41', '42']);
    t.sockets[0].reply({
      inboxSeq: '44',
      hasMore: false,
      resetRequired: false,
      events: [event('43', 'read', { readSeq: '87' }), event('44', 'turnUpdated')],
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event.mock.calls.map(([e]) => e.inboxSeq)).toEqual(['42', '43', '44']);
    expect(t.ws.ready).toBe(true);
    t.ws.stop();
  });
  it('applies a push that arrives during the pull exactly once', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('45', 'messageCreated') });
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'messageUpdated') });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event).not.toHaveBeenCalled();
    t.sockets[0].reply({
      inboxSeq: '45',
      hasMore: true,
      resetRequired: false,
      events: [event('42', 'messageCreated'), event('43', 'hidden', { hiddenAtSeq: '90' })],
    });
    await vi.advanceTimersByTimeAsync(0);
    t.sockets[0].reply({
      inboxSeq: '45',
      hasMore: false,
      resetRequired: false,
      events: [event('44', 'messageUpdated'), event('45', 'messageCreated')],
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event.mock.calls.map(([e]) => e.inboxSeq)).toEqual(['42', '43', '44', '45']);
    expect(t.sockets[0].inboxRequests()).toEqual(['41', '43']);
    t.ws.stop();
  });
  it('merges a reused number of a versioned kind and drops the others', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('42', 'messageCreated') });
    // The server lost its recent writes and replays number 42 for another message.
    t.sockets[0].receive({ type: 'inboxEvent', data: event('42', 'conversationUpdated') });
    t.sockets[0].receive({ type: 'inboxEvent', data: event('42', 'messageCreated') });
    t.sockets[0].receive({ type: 'inboxEvent', data: event('42', 'read', { readSeq: '80' }) });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event.mock.calls.map(([e]) => e.kind)).toEqual([
      'messageCreated',
      'messageCreated',
      'read',
    ]);
    expect(t.hooks.event.mock.calls.every(([replay]) => !replay)).toBe(false);
    expect(t.hooks.event.mock.calls.filter(([e]) => e.inboxSeq === '42').length).toBe(3);
    t.ws.stop();
  });
  it('reloads over HTTP when the pull requires a reset and continues from the returned number', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('45', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    t.sockets[0].reply({ inboxSeq: '50', events: [], hasMore: false, resetRequired: true });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.reset).toHaveBeenCalledWith('50');
    expect(t.hooks.event).not.toHaveBeenCalled();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('51', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event.mock.calls.map(([e]) => e.inboxSeq)).toEqual(['51']);
    t.ws.stop();
  });
  it('rebuilds from HTTP when a pulled page fails to advance the local number', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    // A stream that answers with numbers the page already has while the server runs ahead
    // would otherwise be requested forever.
    t.sockets[0].reply({
      inboxSeq: '46',
      hasMore: true,
      resetRequired: false,
      events: [event('41', 'conversationUpdated', { conversation: null })],
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event).not.toHaveBeenCalled();
    expect(t.hooks.reset).toHaveBeenCalledWith('46');
    expect(t.sockets[0].inboxRequests()).toEqual(['41']);
    // The page continues from the number the reload returned.
    t.sockets[0].receive({ type: 'inboxEvent', data: event('47', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event.mock.calls.map(([e]) => e.inboxSeq)).toEqual(['47']);
    t.ws.stop();
  });
  it('catches up when a pong reports a newer number and reloads when it reports an older one', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'pong', data: { inboxSeq: '43' } });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets[0].inboxRequests()).toEqual(['41']);
    t.sockets[0].reply({
      inboxSeq: '43',
      hasMore: false,
      resetRequired: false,
      events: [event('42', 'read', { readSeq: '86' }), event('43', 'messageCreated')],
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event).toHaveBeenCalledTimes(2);
    t.sockets[0].receive({ type: 'pong', data: { inboxSeq: '40' } });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.reset).toHaveBeenCalledWith('40');
    t.ws.stop();
  });
  it('pings on request and reports each pong', async () => {
    const t = setup();
    const pong = vi.fn();
    Object.assign(t.hooks, { pong });
    await t.ready();
    t.ws.probe();
    expect(JSON.parse(t.sockets[0].sent.at(-1)!)).toEqual({ type: 'ping', data: {} });
    t.sockets[0].receive({ type: 'pong', data: { inboxSeq: welcome.data.inboxSeq } });
    await vi.advanceTimersByTimeAsync(0);
    expect(pong).toHaveBeenCalledTimes(1);
    t.ws.stop();
    t.ws.probe();
    const pings = t.sockets[0].sent.filter(
      (raw) => (JSON.parse(raw) as { type: string }).type === 'ping',
    );
    expect(pings).toHaveLength(1);
  });
  it('reconnects with the local number, resumes from a newer welcome and reloads from an older one', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('42', 'messageCreated') });
    t.sockets[0].disconnect(1006);
    await vi.advanceTimersByTimeAsync(5000);
    t.sockets[1].open();
    const hello = JSON.parse(t.sockets[1].sent[0]) as { data: { inboxSeq?: string } };
    expect(hello.data.inboxSeq).toBe('42');
    t.sockets[1].receive({ ...welcome, data: { ...welcome.data, inboxSeq: '45' } });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets[1].inboxRequests()).toEqual(['42']);
    expect(t.hooks.load).toHaveBeenCalledTimes(1);
    t.sockets[1].disconnect(1006);
    await vi.advanceTimersByTimeAsync(5000);
    t.sockets[2].open();
    t.sockets[2].receive(welcome);
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.reset).toHaveBeenCalledWith('41');
    t.ws.stop();
  });
  it('loads over HTTP again when the first load never finished', async () => {
    const load = deferred<void>();
    const t = setup();
    t.hooks.load.mockReturnValueOnce(load.promise);
    t.ws.start();
    await vi.advanceTimersByTimeAsync(0);
    t.sockets[0].open();
    t.sockets[0].receive(welcome);
    await vi.advanceTimersByTimeAsync(0);
    expect(t.ws.ready).toBe(false);
    // Events that arrive during the load wait for it instead of racing the HTTP list.
    t.sockets[0].receive({ type: 'inboxEvent', data: event('42', 'messageCreated') });
    expect(t.hooks.event).not.toHaveBeenCalled();
    load.resolve();
    await vi.advanceTimersByTimeAsync(0);
    expect(t.ws.ready).toBe(true);
    expect(t.hooks.event).toHaveBeenCalledTimes(1);
    t.ws.stop();
  });
  it('keeps exactly one pull in flight however many pushes point at the same gap', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'messageCreated') });
    t.sockets[0].receive({ type: 'inboxEvent', data: event('46', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets[0].inboxRequests()).toEqual(['41']);
    t.sockets[0].reply({
      inboxSeq: '46',
      hasMore: true,
      resetRequired: false,
      events: [event('42', 'messageCreated'), event('43', 'messageUpdated')],
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets[0].inboxRequests()).toEqual(['41', '43']);
    t.sockets[0].reply({
      inboxSeq: '46',
      hasMore: false,
      resetRequired: false,
      events: [
        event('44', 'read', { readSeq: '88' }),
        event('45', 'turnUpdated'),
        event('46', 'read', { readSeq: '89' }),
      ],
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.hooks.event.mock.calls.map(([e]) => e.inboxSeq)).toEqual([
      '42',
      '43',
      '44',
      '45',
      '46',
    ]);
    t.ws.stop();
  });
  it('reconnects only after three consecutive failed pulls', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets[0].inboxRequests()).toEqual(['41']);
    // Each timeout retries the pull with a backoff instead of tearing the connection down.
    await vi.advanceTimersByTimeAsync(10000);
    expect(t.sockets[0].readyState).toBe(1);
    await vi.advanceTimersByTimeAsync(1000);
    expect(t.sockets[0].inboxRequests()).toEqual(['41', '41']);
    await vi.advanceTimersByTimeAsync(10000);
    expect(t.sockets[0].readyState).toBe(1);
    await vi.advanceTimersByTimeAsync(2000);
    expect(t.sockets[0].inboxRequests()).toEqual(['41', '41', '41']);
    await vi.advanceTimersByTimeAsync(10000);
    expect(t.request).toHaveBeenCalledTimes(1);
    // The third failure in a row reconnects.
    await vi.advanceTimersByTimeAsync(5000);
    expect(t.request).toHaveBeenCalledTimes(2);
    t.ws.stop();
  });
  it('retries a pull the server refused as UNAVAILABLE like a timeout before reconnecting', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    const unavailable = (code: number) => {
      const request = JSON.parse(
        t.sockets[0].sent.filter((raw) => raw.includes('"syncInbox"')).at(-1)!,
      ) as { id: string };
      t.sockets[0].receive({
        type: 'error',
        replyTo: request.id,
        data: { code, message: 'unavailable' },
      });
    };
    // A retryable refusal: the server is up but its dependencies are not.
    unavailable(errors.UNAVAILABLE);
    await vi.advanceTimersByTimeAsync(0);
    expect(t.sockets[0].readyState).toBe(1);
    await vi.advanceTimersByTimeAsync(1000);
    expect(t.sockets[0].inboxRequests()).toEqual(['41', '41']);
    unavailable(errors.UNAVAILABLE);
    await vi.advanceTimersByTimeAsync(0);
    await vi.advanceTimersByTimeAsync(2000);
    expect(t.sockets[0].inboxRequests()).toEqual(['41', '41', '41']);
    expect(t.request).toHaveBeenCalledTimes(1);
    unavailable(errors.UNAVAILABLE);
    await vi.advanceTimersByTimeAsync(5000);
    expect(t.request).toHaveBeenCalledTimes(2);
    t.ws.stop();
  });
  it('still reconnects at once when a pull is refused for a reason that is not transient', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    const request = JSON.parse(
      t.sockets[0].sent.filter((raw) => raw.includes('"syncInbox"')).at(-1)!,
    ) as { id: string };
    t.sockets[0].receive({
      type: 'error',
      replyTo: request.id,
      data: { code: errors.FORBIDDEN, message: 'forbidden' },
    });
    await vi.advanceTimersByTimeAsync(5000);
    expect(t.request).toHaveBeenCalledTimes(2);
    t.ws.stop();
  });
  it('resets the pull failure count once a pull succeeds', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    await vi.advanceTimersByTimeAsync(11000);
    await vi.advanceTimersByTimeAsync(1000);
    expect(t.sockets[0].inboxRequests()).toEqual(['41', '41']);
    t.sockets[0].reply({
      inboxSeq: '44',
      hasMore: false,
      resetRequired: false,
      events: [
        event('42', 'messageCreated'),
        event('43', 'read', { readSeq: '87' }),
        event('44', 'messageCreated'),
      ],
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(t.ws.ready).toBe(true);
    // A later gap starts over: two failures must not reconnect.
    t.sockets[0].receive({ type: 'inboxEvent', data: event('46', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    await vi.advanceTimersByTimeAsync(10000);
    await vi.advanceTimersByTimeAsync(1000);
    await vi.advanceTimersByTimeAsync(10000);
    await vi.advanceTimersByTimeAsync(2000);
    await vi.advanceTimersByTimeAsync(5000);
    expect(t.request).toHaveBeenCalledTimes(1);
    expect(t.sockets[0].readyState).toBe(1);
    t.ws.stop();
  });
  it('discards a frame that fails to parse without reconnecting', async () => {
    const t = setup();
    await t.ready();
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    t.sockets[0].onmessage?.({ data: '{"type":"inboxEvent","data":{' });
    t.sockets[0].onmessage?.({ data: '{"type":"madeUp","data":{}}' });
    t.sockets[0].onmessage?.({ data: 42 });
    await vi.advanceTimersByTimeAsync(60000);
    expect(t.request).toHaveBeenCalledTimes(1);
    expect(t.sockets[0].readyState).toBe(1);
    expect(t.ws.ready).toBe(true);
    expect(warn).toHaveBeenCalledTimes(3);
    expect(t.hooks.event).not.toHaveBeenCalled();
    warn.mockRestore();
    t.ws.stop();
  });
  it('does not reconnect when applying an event or a frame throws', async () => {
    const t = setup();
    await t.ready();
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    t.hooks.event.mockImplementation(() => {
      throw new Error('store rejected the event');
    });
    t.hooks.frame.mockImplementation(() => {
      throw new Error('render failed');
    });
    t.sockets[0].receive({ type: 'inboxEvent', data: event('42', 'messageCreated') });
    t.sockets[0].receive({
      type: 'presence',
      data: { userId: '1001', state: 'online' },
    });
    await vi.advanceTimersByTimeAsync(60000);
    expect(t.request).toHaveBeenCalledTimes(1);
    expect(t.sockets[0].readyState).toBe(1);
    expect(warn).toHaveBeenCalledTimes(2);
    expect(t.hooks.frame).toHaveBeenCalledTimes(1);
    warn.mockRestore();
    t.ws.stop();
  });
  it('foreground wake reconnects without waiting for backoff', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].disconnect(4010);
    t.ws.wake();
    await vi.advanceTimersByTimeAsync(0);
    expect(t.request).toHaveBeenCalledTimes(2);
    t.ws.stop();
  });
  it('discards a failed pull from the old connection after a restart', async () => {
    const t = setup();
    await t.ready();
    t.sockets[0].receive({ type: 'inboxEvent', data: event('44', 'messageCreated') });
    await vi.advanceTimersByTimeAsync(0);
    t.ws.stop();
    t.ws.start();
    await t.ready();
    // The old pull's rejection arrives after the restart and must not disturb the new page.
    await vi.advanceTimersByTimeAsync(0);
    expect(t.ws.ready).toBe(true);
    expect(t.sockets.at(-1)!.readyState).toBe(1);
    t.ws.stop();
  });
});
it('immediately disables sends on a browser offline event and waits for online wake', async () => {
  const s = setup();
  await s.ready();
  s.ws.offline();
  expect(s.ws.ready).toBe(false);
  expect(s.sockets[0].readyState).toBe(3);
  await vi.advanceTimersByTimeAsync(60000);
  expect(s.sockets).toHaveLength(1);
  s.ws.wake();
  await vi.advanceTimersByTimeAsync(0);
  expect(s.sockets).toHaveLength(2);
  s.ws.stop();
});
