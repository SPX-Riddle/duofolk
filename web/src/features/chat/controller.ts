import { endpoints } from '../../shared/endpoints';
import { errors, limits } from '../../shared/protocol/constants';
import { createStore } from 'zustand/vanilla';
import type { Conversation, Message, Profile } from '../../shared/protocol/common';
import type { ConversationsListData, ConversationsMessagesData } from '../../shared/protocol/http';
import type { ProtocolFrame, WebInboxEventData, WebSendMessage } from '../../shared/protocol/web';
import { ApiClient, ApiError, isInaccessible } from '../../shared/api';
import { SessionScope } from '../../shared/session';
import type { QueryClient } from '@tanstack/react-query';
import type { WebSocketClient } from '../../shared/ws';
import { utcNow } from '../../shared/operations';
import {
  advanceThrough,
  copyState,
  emptyConversation,
  mergeStream,
  putMessage,
  putTurn,
  removeMessage,
  sequence,
  userContent,
  type ConversationState,
  type Intent,
  type Slice,
} from './model';

/** The list summary fields the server would render for this message as the newest one. */
function previewOf(message: Message): {
  kind: 'user' | 'system';
  status: 'normal' | 'recalled';
  preview: string;
} {
  if (message.status === 'recalled') return { kind: message.kind, status: 'recalled', preview: '' };
  const content = message.content;
  if (message.kind === 'system') {
    const type = (content as { type?: unknown } | undefined)?.type;
    return { kind: 'system', status: 'normal', preview: typeof type === 'string' ? type : '' };
  }
  const text = (content as { text?: unknown } | undefined)?.text;
  return { kind: 'user', status: 'normal', preview: typeof text === 'string' ? text : '' };
}
function mentionsViewer(message: Message, viewer: string | undefined): boolean {
  if (!viewer) return false;
  const content = userContent(message);
  return !!content?.mentions.some((mention) => mention === 'all' || mention === viewer);
}
/** Errors that a resend with the same request cannot resolve; only deletion remains. */
const UNRESENDABLE: number[] = [errors.NOT_FRIENDS, errors.FORBIDDEN, errors.MESSAGE_TOO_LONG];
export const canResend = (error: number | undefined) =>
  error !== undefined && !UNRESENDABLE.includes(error);

type List = { items: Conversation[]; nextCursor: string | null };
/** The peer no longer lists the sender; the send stays visible to the sender only. */
const REJECTED_LIMIT = 200;
/** The server counts unread messages up to this number; the list shows more as 99+. */
const MAX_UNREAD = 100;
const rejectedKey = (user: string) => `duofolk.rejectedSends.${user}`;
/** How often a page asks whether the server can check accounts again after it refused a send. */
const PROBE_INTERVAL_MS = 500;
export class ChatController {
  readonly store = createStore(() => ({
    conversations: { items: [], nextCursor: null } as List,
    rooms: {} as Record<string, ConversationState>,
    /** What this page knows about each user, keyed by ID and fed by every list, member and event
     * that carries a profile; the avatar reads it instead of requesting per avatar. */
    profiles: {} as Record<string, Profile>,
    intents: {} as Record<string, Intent>,
    accepted: {} as Record<string, true>,
    drafts: {} as Record<string, string>,
    active: null as string | null,
    listError: undefined as unknown,
    location: null as { roomId: string; messageId: string } | null,
  }));
  private socket?: WebSocketClient;
  private eviction = new Map<string, ReturnType<typeof setTimeout>>();
  private receipts = new Map<string, ReturnType<typeof setTimeout>>();
  private cancellations = new Map<string, { room: string; timer: ReturnType<typeof setTimeout> }>();
  private listRevision = 0;
  /** Whether the reader of each conversation sits on its newest message. */
  private watching = new Map<string, boolean>();
  private readSentAt = new Map<string, number>();
  private readQueued = new Map<string, string>();
  private readTimers = new Map<string, ReturnType<typeof setTimeout>>();
  private fetching = new Set<string>();
  /** Sends the server refused while it could not check the account; they go out again at the next pong. */
  private held = new Set<string>();
  private probing?: ReturnType<typeof setInterval>;
  constructor(
    private api: ApiClient,
    private scope: SessionScope,
    private readonly queries?: QueryClient,
    private readonly agentsChanged: () => void = () => {},
  ) {}
  attach(socket: WebSocketClient) {
    this.socket = socket;
  }
  private selfId() {
    return this.scope.store.getState().user?.id;
  }
  clear() {
    for (const pending of this.cancellations.values()) clearTimeout(pending.timer);
    this.cancellations.clear();
    for (const timer of [
      ...this.eviction.values(),
      ...this.receipts.values(),
      ...this.readTimers.values(),
    ])
      clearTimeout(timer);
    this.eviction.clear();
    this.receipts.clear();
    this.readTimers.clear();
    this.readQueued.clear();
    this.readSentAt.clear();
    this.watching.clear();
    this.fetching.clear();
    this.stopProbing();
    ++this.listRevision;
    this.store.setState({
      conversations: { items: [], nextCursor: null },
      rooms: {},
      profiles: {},
      intents: {},
      accepted: {},
      drafts: {},
      active: null,
      listError: undefined,
      location: null,
    });
  }
  private room(id: string) {
    return this.store.getState().rooms[id];
  }
  /** Keeps what a list, member list, message or event revealed about users, by ID. */
  remember(...profiles: (Partial<Profile> | undefined | null)[]) {
    const known = this.store.getState().profiles;
    const updates: Record<string, Profile> = {};
    for (const profile of profiles) {
      if (!profile?.id) continue;
      const old = known[profile.id];
      const previous = old as unknown as Record<string, unknown> | undefined;
      // A field the record carries replaces the known one when it differs; a field it omits
      // keeps the known value, so a bare sender ID never erases a full profile.
      const next: Record<string, unknown> = { ...previous };
      let changed = old === undefined;
      for (const [key, value] of Object.entries(profile)) {
        if (value === undefined || previous?.[key] === value) continue;
        next[key] = value;
        changed = true;
      }
      if (changed) updates[profile.id] = next as unknown as Profile;
    }
    if (!Object.keys(updates).length) return;
    this.store.setState((state) => {
      let conversationsChanged = false;
      const items = state.conversations.items.map((conversation) => {
        const changed = conversation.peer && updates[conversation.peer.id];
        if (!changed) return conversation;
        const nickname = changed.nickname ?? conversation.peer!.nickname;
        const peer = { ...conversation.peer!, nickname };
        if (changed.status === 'active') delete peer.status;
        else if (changed.status) peer.status = changed.status;
        if (nickname === conversation.peer!.nickname && peer.status === conversation.peer!.status)
          return conversation;
        conversationsChanged = true;
        return {
          ...conversation,
          peer,
        };
      });
      return {
        profiles: { ...state.profiles, ...updates },
        ...(conversationsChanged ? { conversations: { ...state.conversations, items } } : {}),
      };
    });
  }

  /** Updates a friend's remark on any cached direct conversation immediately after it is saved. */
  rememberRemark(userId: string, remark: string) {
    const nextRemark = remark || null;
    this.store.setState((state) => {
      let changed = false;
      const items = state.conversations.items.map((conversation) => {
        if (conversation.kind !== 'direct' || conversation.peer?.id !== userId) return conversation;
        if ((conversation.peer.remark || null) === nextRemark) return conversation;
        changed = true;
        return { ...conversation, peer: { ...conversation.peer, remark: nextRemark } };
      });
      return changed ? { conversations: { ...state.conversations, items } } : state;
    });
  }
  /** What the page knows about a user from the data it already loaded; never a request. */
  profile(id: string): Profile | undefined {
    return this.store.getState().profiles[id];
  }
  private mutate(id: string, fn: (room: ConversationState) => void, slice: Slice = 'all') {
    const old = this.room(id);
    if (!old) return;
    const room = copyState(old, slice);
    fn(room);
    this.store.setState((state) => ({ rooms: { ...state.rooms, [id]: room } }));
  }
  async activate(id: string) {
    const old = this.store.getState().active;
    if (old && old !== id) this.leave(old);
    clearTimeout(this.eviction.get(id));
    this.eviction.delete(id);
    this.store.setState({ active: id });
    this.restoreRejected(id);
    if (!this.room(id) || this.room(id)?.error) {
      this.store.setState((state) => ({ rooms: { ...state.rooms, [id]: emptyConversation() } }));
      await this.loadRoom(id);
    }
  }
  /** Loads the newest page of one conversation over HTTP; events keep it current afterwards. */
  private async loadRoom(id: string) {
    const generation = this.scope.generation;
    const room = this.room(id);
    if (!room) return;
    try {
      const data = await this.api.request<ConversationsMessagesData>(
        endpoints.conversations.messages(id, { limit: 50 }),
        { active: true },
      );
      if (!this.scope.current(generation) || this.room(id) !== room) return;
      this.mutate(id, (current) => {
        for (const message of data.items) putMessage(current, message);
        advanceThrough(current, data.range.toSeq);
        current.visibleFrom = data.visibleFromSeq;
        current.expiredBefore = data.expiredBeforeSeq;
        if (data.expiredBeforeSeq)
          for (const message of Object.values(current.messages))
            if (sequence(message.seq, data.expiredBeforeSeq!) < 0)
              removeMessage(current, message.id);
        current.olderCursor = data.nextCursor;
        current.hasOlder = data.hasMore;
        current.loading = false;
        current.error = undefined;
      });
      this.remember(...data.items.map((message) => message.sender));
    } catch (error) {
      if (this.scope.current(generation) && this.room(id) === room) this.failed(id, error);
    }
  }
  leave(id: string) {
    if (this.store.getState().active === id) this.store.setState({ active: null });
    this.watching.delete(id);
    clearTimeout(this.eviction.get(id));
    this.eviction.set(
      id,
      setTimeout(() => {
        if (this.store.getState().active === id) return;
        this.store.setState((state) => {
          const rooms = { ...state.rooms };
          delete rooms[id];
          return { rooms };
        });
        this.eviction.delete(id);
      }, 300000),
    );
  }
  scroll(id: string, atBottom: boolean) {
    this.watching.set(id, atBottom);
  }
  async older(id: string) {
    const generation = this.scope.generation;
    const current = this.room(id);
    if (!current?.hasOlder || !current.olderCursor) return;
    try {
      const data = await this.api.request<ConversationsMessagesData>(
        endpoints.conversations.messages(id, { beforeSeq: current.olderCursor, limit: 50 }),
        { active: true },
      );
      if (!this.scope.current(generation) || this.room(id) !== current) return;
      this.mutate(id, (room) => {
        for (const message of data.items) putMessage(room, message);
        room.olderCursor = data.nextCursor;
        room.hasOlder = data.hasMore;
      });
    } catch (error) {
      if (this.scope.current(generation)) this.failed(id, error);
    }
  }
  async locate(id: string, messageId: string, seq: string) {
    const generation = this.scope.generation;
    const page = await this.api.request<ConversationsMessagesData>(
      endpoints.conversations.messages(id, {
        beforeSeq: (BigInt(seq) + 1n).toString(),
        limit: 30,
      }),
      { active: true },
    );
    if (!this.scope.current(generation) || this.store.getState().active !== id) return false;
    if (!page.items.some((message) => message.id === messageId && message.status === 'normal'))
      throw new ApiError(200, errors.NOT_FOUND);
    this.mutate(id, (room) => {
      for (const message of page.items) putMessage(room, message);
    });
    this.store.setState({ location: { roomId: id, messageId } });
    return true;
  }
  /** Loads messages from `seq` onward and anchors the timeline on the first one still visible. */
  async locateSeq(id: string, seq: string) {
    const generation = this.scope.generation;
    const page = await this.api.request<ConversationsMessagesData>(
      endpoints.conversations.messages(id, {
        afterSeq: (BigInt(seq) - 1n).toString(),
        limit: 30,
      }),
      { active: true },
    );
    if (!this.scope.current(generation) || this.store.getState().active !== id) return false;
    const first = page.items.find((message) => sequence(message.seq, seq) >= 0);
    if (!first) return false;
    this.mutate(id, (room) => {
      for (const message of page.items) putMessage(room, message);
    });
    this.store.setState({ location: { roomId: id, messageId: first.id } });
    return true;
  }
  latest() {
    this.store.setState({ location: null });
  }
  /** Loads the conversation list over HTTP: once when the page opens, again after a reset. */
  async list(more = false) {
    const revision = ++this.listRevision,
      generation = this.scope.generation;
    try {
      const data = await this.api.request<ConversationsListData>(
        endpoints.conversations.list({
          limit: 50,
          ...(more ? { cursor: this.store.getState().conversations.nextCursor } : {}),
        }),
        { active: true },
      );
      if (!this.scope.current(generation) || revision !== this.listRevision) return;
      const items = more
        ? [
            ...new Map(
              [...this.store.getState().conversations.items, ...data.items].map((item) => [
                item.id,
                item,
              ]),
            ).values(),
          ]
        : data.items;
      this.store.setState({
        conversations: { items, nextCursor: data.nextCursor },
        listError: undefined,
      });
      this.remember(...data.items.map((item) => item.peer));
    } catch (error) {
      if (this.scope.current(generation) && revision === this.listRevision)
        this.store.setState({ listError: error });
      throw error;
    }
  }
  /** The connection's first load: the conversation list; the open room loads when it mounts. */
  async synchronize() {
    await this.list();
  }
  /** The event stream no longer reaches the local number: reload what the page shows. */
  async reset() {
    const generation = this.scope.generation;
    const active = this.store.getState().active;
    for (const timer of this.eviction.values()) clearTimeout(timer);
    this.eviction.clear();
    this.store.setState((state) => ({
      rooms: active && state.rooms[active] ? { [active]: emptyConversation() } : {},
      conversations: { items: [], nextCursor: null },
      listError: undefined,
      location: null,
    }));
    try {
      await this.list();
    } catch {
      /* list() records the error; the open room still reloads below */
    }
    if (this.scope.current(generation) && active && this.room(active)) await this.loadRoom(active);
    // A reset is also a reconnect: sends the page never confirmed get their one verification.
    if (this.scope.current(generation)) this.verifyPending();
  }
  private failed(id: string, error: unknown) {
    if (isInaccessible(error)) {
      this.mutate(id, (room) => {
        Object.assign(room, emptyConversation(), { loading: false, error });
      });
      this.store.setState((state) => {
        const drafts = { ...state.drafts };
        delete drafts[id];
        return {
          drafts,
          intents: Object.fromEntries(
            Object.entries(state.intents).filter(
              ([, intent]) => intent.frame.data.conversationId !== id,
            ),
          ),
        };
      });
      return;
    }
    this.mutate(id, (room) => {
      room.loading = false;
      room.error = error;
    });
  }
  draft(id: string, text: string) {
    this.store.setState((state) => ({ drafts: { ...state.drafts, [id]: text } }));
  }
  send(id: string, content: WebSendMessage['data']['content'], preserveDraft = false): string {
    if (!this.socket?.ready) throw new Error('Connection is not ready');
    // Errors the request itself cannot survive stay on this side of the connection.
    if (!content.text.trim() && content.attachmentIds.length === 0 && !content.forward)
      throw new ApiError(200, errors.INVALID_MESSAGE);
    if (Array.from(content.text).length > limits.message.maxTextCodePoints)
      throw new ApiError(200, errors.MESSAGE_TOO_LONG);
    if (content.attachmentIds.length > limits.message.maxAttachments)
      throw new ApiError(200, errors.TOO_MANY_ATTACHMENTS);
    const key = crypto.randomUUID();
    const frame: WebSendMessage = {
      type: 'sendMessage',
      id: key,
      data: { conversationId: id, clientRequestId: key, requestCreatedAt: utcNow(), content },
    };
    this.store.setState((state) => ({
      intents: { ...state.intents, [key]: { frame, status: 'pending', createdAt: Date.now() } },
    }));
    this.submit(key);
    if (!preserveDraft) this.draft(id, '');
    return key;
  }
  waitForSend(key: string) {
    const generation = this.scope.generation;
    return new Promise<void>((resolve, reject) => {
      const inspect = () => {
        const state = this.store.getState();
        if (!this.scope.current(generation)) return new Error('Session changed');
        if (state.accepted[key]) return true;
        const intent = state.intents[key];
        if (!intent) return new Error('Send result unavailable');
        if (intent.status === 'failed')
          return new ApiError(200, intent.error ?? errors.INVALID_ARGUMENT);
        if (intent.status === 'unconfirmed') return new Error('Send result is unconfirmed');
        return false;
      };
      const finish = (result: ReturnType<typeof inspect>) => {
        if (result === true) resolve();
        else if (result instanceof Error) reject(result);
      };
      const initial = inspect();
      if (initial) {
        finish(initial);
        return;
      }
      const unsubscribe = this.store.subscribe(() => {
        const result = inspect();
        if (result) {
          unsubscribe();
          finish(result);
        }
      });
    });
  }
  /** Sends the stored frame; the server answers with the original receipt when it already stored it. */
  private submit(key: string) {
    const intent = this.store.getState().intents[key];
    if (!intent || intent.status !== 'pending' || !this.socket?.ready) return;
    if (
      Date.now() - Date.parse(intent.frame.data.requestCreatedAt.replace(' ', 'T') + 'Z') >
      86400000
    ) {
      this.intent(key, { status: 'failed', error: errors.REQUEST_EXPIRED });
      return;
    }
    try {
      this.socket.send(intent.frame);
      this.armReceipt(key);
    } catch {
      /* The intent stays pending; connected() verifies it once the connection returns. */
    }
  }
  private armReceipt(key: string) {
    clearTimeout(this.receipts.get(key));
    this.receipts.set(
      key,
      setTimeout(() => {
        const intent = this.store.getState().intents[key];
        if (!intent || intent.status !== 'pending') return;
        if (!intent.autoResent) {
          this.intent(key, { autoResent: true });
          this.submit(key);
        } else {
          this.intent(key, { status: 'unconfirmed' });
        }
      }, 10000),
    );
  }
  /** Verifies an uncertain send again at the user's request. */
  resend(key: string) {
    const intent = this.store.getState().intents[key];
    if (!intent || intent.status === 'pending') return;
    // A manual verification does not grant another automatic one.
    this.intent(key, { status: 'pending', autoResent: true });
    this.submit(key);
  }
  discard(key: string) {
    clearTimeout(this.receipts.get(key));
    this.receipts.delete(key);
    this.store.setState((state) => {
      if (!state.intents[key]) return {};
      const intents = { ...state.intents };
      delete intents[key];
      return { intents };
    });
  }
  disconnected() {
    for (const timer of this.receipts.values()) clearTimeout(timer);
    this.receipts.clear();
    // connected() verifies held sends like every other pending one.
    this.stopProbing();
  }
  connected() {
    this.verifyPending();
  }
  /**
   * The server answered a send with AUTH_SERVICE_UNAVAILABLE, so it was not taken. Pings ask until a pong shows
   * the account check works again; the receipt timer still resends after its delay if none comes.
   */
  private hold(frameId: string) {
    const held = Object.entries(this.store.getState().intents).find(
      ([, intent]) =>
        intent.frame.id === frameId && intent.status === 'pending' && !intent.autoResent,
    );
    if (!held) return;
    this.held.add(held[0]);
    this.probing ??= setInterval(() => {
      try {
        this.socket?.probe();
      } catch {
        /* The heartbeat or a reconnect takes over. */
      }
    }, PROBE_INTERVAL_MS);
  }
  /** Resends held sends at once, as their one automatic resend, with the same request. */
  serviceAvailable() {
    if (!this.held.size) return;
    const keys = [...this.held];
    this.stopProbing();
    for (const key of keys) {
      const intent = this.store.getState().intents[key];
      if (intent?.status !== 'pending' || intent.autoResent) continue;
      this.intent(key, { autoResent: true });
      this.submit(key);
    }
  }
  private stopProbing() {
    clearInterval(this.probing);
    this.probing = undefined;
    this.held.clear();
  }
  /** Re-checks sends this page never confirmed; the server answers with the original receipt. */
  private verifyPending() {
    for (const [key, intent] of Object.entries(this.store.getState().intents))
      if (intent.status === 'pending') {
        if (!intent.autoResent) {
          // The receipt may have been lost with the connection; verify once with the same request.
          this.intent(key, { autoResent: true });
          this.submit(key);
        } else this.armReceipt(key);
      }
  }
  private accepted(key: string) {
    this.store.setState((state) => {
      if (state.accepted[key]) return {};
      const accepted = Object.fromEntries(Object.entries(state.accepted).slice(-999)) as Record<
        string,
        true
      >;
      accepted[key] = true;
      return { accepted };
    });
  }
  private intent(key: string, patch: Partial<Intent>) {
    this.store.setState((state) =>
      state.intents[key]
        ? { intents: { ...state.intents, [key]: { ...state.intents[key], ...patch } } }
        : {},
    );
  }
  /** Replies on this connection: send results, turn streams and stop requests. */
  frame(frame: ProtocolFrame, maxText: number) {
    if ((frame.type === 'cancelTurnAccepted' || frame.type === 'error') && frame.replyTo) {
      const pending = this.cancellations.get(frame.replyTo);
      if (pending) {
        clearTimeout(pending.timer);
        this.cancellations.delete(frame.replyTo);
        if (frame.type === 'error')
          this.failed(pending.room, new ApiError(200, frame.data.code, frame.data.data));
      }
      if (frame.type === 'cancelTurnAccepted' && this.room(frame.data.conversationId))
        this.mutate(frame.data.conversationId, (room) => {
          const old = room.turns[frame.data.turnId];
          if (old) putTurn(room, { ...old, ...frame.data });
        });
    }
    if (
      frame.type === 'error' &&
      frame.replyTo &&
      frame.data.code === errors.AUTH_SERVICE_UNAVAILABLE
    )
      this.hold(frame.replyTo);
    if (frame.type === 'messageAccepted' || frame.type === 'messageRejected') {
      const key = frame.data.clientRequestId,
        intent = this.store.getState().intents[key];
      if (!intent || intent.frame.id !== frame.replyTo) return;
      clearTimeout(this.receipts.get(key));
      this.receipts.delete(key);
      if (frame.type === 'messageRejected') {
        this.intent(key, { status: 'failed', error: frame.data.error.code });
        if (frame.data.error.code === errors.NOT_FRIENDS) this.saveRejected();
      } else {
        // The local bubble keeps its content and takes its place by the receipt's seq.
        const receipt = frame.data.receipt;
        this.intent(key, {
          message: { id: receipt.messageId, seq: receipt.seq, sentAt: receipt.sentAt },
        });
        this.accepted(key);
      }
    } else if (frame.type === 'turnStream')
      this.mutate(
        frame.data.conversationId,
        (room) => mergeStream(room, frame.data, maxText),
        'streams',
      );
  }
  /** Applies one inbox event; local state only, with one HTTP exception for an unseen conversation. */
  event(event: WebInboxEventData, replay = false) {
    const id = event.conversationId;
    switch (event.kind) {
      case 'messageCreated': {
        const message = event.message;
        if (!message) break;
        const notice = message.kind === 'system' ? (message.content as { type?: unknown }) : null;
        if (notice?.type === 'agentCreated' || notice?.type === 'agentBanned') this.agentsChanged();
        const mine = message.sender !== undefined && message.sender.id === this.selfId();
        this.remember(message.sender, event.conversation?.peer);
        const key = event.clientRequestId;
        if (key) {
          this.discard(key);
          this.accepted(key);
        } else if (mine) {
          this.dropPlacedSend(message);
        }
        if (this.room(id))
          this.mutate(id, (room) => {
            delete room.removed[message.id];
            putMessage(room, message);
            advanceThrough(room, message.seq);
          });
        this.bumpConversation(id, message, replay, mine, event.conversation ?? undefined);
        break;
      }
      case 'messageUpdated': {
        const messageId = event.messageId;
        if (!messageId) break;
        if (this.room(id))
          this.mutate(id, (room) => {
            if (event.message) {
              delete room.removed[messageId];
              putMessage(room, event.message);
            } else {
              // A synchronized event without the message: the viewer can no longer see it.
              removeMessage(room, messageId);
            }
          });
        if (event.message?.status === 'recalled')
          this.retirePreview(id, event.message.seq, previewOf(event.message));
        break;
      }
      case 'messageRemoved': {
        const messageId = event.messageId;
        if (!messageId) break;
        const seq = this.room(id)?.messages[messageId]?.seq;
        if (this.room(id)) this.mutate(id, (room) => removeMessage(room, messageId));
        if (seq) this.retirePreview(id, seq);
        break;
      }
      case 'read': {
        const readSeq = event.readSeq;
        if (!readSeq) break;
        this.advanceRead(id, readSeq, event.unread ?? 0);
        break;
      }
      case 'hidden':
        this.store.setState((state) => ({
          conversations: {
            ...state.conversations,
            items: state.conversations.items.filter((conversation) => conversation.id !== id),
          },
        }));
        break;
      case 'conversationUpdated': {
        const conversation = event.conversation;
        if (!('conversation' in event)) break;
        if (conversation) this.remember(conversation.peer);
        this.store.setState((state) => {
          const index = state.conversations.items.findIndex((item) => item.id === id);
          const items = state.conversations.items.filter((item) => item.id !== id);
          // A conversation this page does not list stays hidden; only listed ones are replaced.
          if (conversation && index >= 0)
            items.splice(Math.min(index, items.length), 0, conversation);
          return { conversations: { ...state.conversations, items } };
        });
        if (this.queries)
          void this.queries.invalidateQueries({
            predicate: (query) =>
              query.queryKey[1] === endpoints.conversations.get(id) ||
              query.queryKey[1] === endpoints.conversations.members(id),
          });
        if (!conversation && this.store.getState().active === id)
          this.failed(id, new ApiError(200, errors.NOT_MEMBER));
        break;
      }
      case 'turnUpdated': {
        if (!event.turn || !this.room(id)) break;
        this.mutate(id, (room) => putTurn(room, event.turn!));
        break;
      }
    }
  }
  /** The viewer's own read position moving on any of their tabs. */
  private advanceRead(id: string, readSeq: string, unread: number) {
    this.store.setState((state) => {
      const index = state.conversations.items.findIndex((item) => item.id === id);
      if (index < 0) return {};
      const conversation = state.conversations.items[index];
      if (sequence(readSeq, conversation.readSeq) <= 0) return {};
      // Sequence numbers may skip, so the count comes from the server, never from subtracting them.
      const next = { ...conversation, readSeq, unread };
      if (sequence(readSeq, conversation.lastSeq) >= 0) delete next.hasUnreadMention;
      return {
        conversations: {
          ...state.conversations,
          items: state.conversations.items.map((item, at) => (at === index ? next : item)),
        },
      };
    });
  }
  /** A send of this person whose request id this page never knew; its receipt placed a bubble. */
  private dropPlacedSend(message: Message) {
    const intents = this.store.getState().intents;
    const match = Object.entries(intents).find(
      ([, intent]) =>
        intent.frame.data.conversationId === message.conversationId &&
        intent.message !== undefined &&
        (intent.message.id === message.id || intent.message.seq === message.seq),
    );
    if (match) this.discard(match[0]);
  }
  /** Moves the conversation to the front with the message as its newest, unless a replay brought an old one. */
  /** `summary` comes with the first message the viewer sees in a conversation. */
  private bumpConversation(
    id: string,
    message: Message,
    replay: boolean,
    mine: boolean,
    summary?: Conversation,
  ) {
    const state = this.store.getState();
    const index = state.conversations.items.findIndex((item) => item.id === id);
    if (index < 0) {
      // A conversation this page has never listed: the event's summary, else the one event that may fetch.
      if (summary) this.insertSummary(summary);
      else if (!replay) this.fetchSummary(id);
      return;
    }
    const conversation = state.conversations.items[index];
    const newer = sequence(message.seq, conversation.lastSeq) > 0;
    if (replay && !newer) return;
    const viewer = this.selfId();
    const seen = state.active === id && this.watching.get(id) === true;
    let readSeq = conversation.readSeq;
    if (mine && sequence(message.seq, readSeq) > 0) readSeq = message.seq;
    else if (seen && sequence(message.seq, readSeq) > 0) readSeq = message.seq;
    const lastSeq = newer ? message.seq : conversation.lastSeq;
    // Reading moves past everything before this message; another person's unseen message adds one.
    const unread =
      readSeq !== conversation.readSeq
        ? 0
        : sequence(message.seq, readSeq) > 0 && !replay
          ? Math.min(MAX_UNREAD, conversation.unread + 1)
          : conversation.unread;
    const next: Conversation = {
      ...conversation,
      lastSeq,
      readSeq,
      unread,
      lastMessage: newer
        ? {
            seq: message.seq,
            senderId: message.sender?.id ?? null,
            ...previewOf(message),
            sentAt: message.sentAt,
          }
        : conversation.lastMessage,
    };
    if (next.unread === 0) delete next.hasUnreadMention;
    else if (!mine && mentionsViewer(message, viewer)) next.hasUnreadMention = true;
    const items = [...state.conversations.items];
    if (replay) items[index] = next;
    else {
      items.splice(index, 1);
      items.unshift(next);
    }
    this.store.setState({ conversations: { ...state.conversations, items } });
    if (seen && readSeq !== conversation.readSeq) this.markRead(id, readSeq);
  }
  /** The summary of a conversation this page has never listed, inserted at the front. */
  private fetchSummary(id: string) {
    if (this.fetching.has(id)) return;
    this.fetching.add(id);
    const generation = this.scope.generation;
    this.api
      .request<Conversation>(endpoints.conversations.get(id), { active: true })
      .then((conversation) => {
        this.fetching.delete(id);
        if (!this.scope.current(generation)) return;
        this.insertSummary(conversation);
      })
      .catch(() => this.fetching.delete(id));
  }
  /** Lists a conversation this page did not list yet, at the front. */
  private insertSummary(conversation: Conversation) {
    const state = this.store.getState();
    if (state.conversations.items.some((item) => item.id === conversation.id)) return;
    this.store.setState({
      conversations: {
        ...state.conversations,
        items: [conversation, ...state.conversations.items],
      },
    });
    this.remember(conversation.peer);
  }
  /** The newest message changed its visibility: the list preview follows what a reload would show. */
  private retirePreview(id: string, seq: string, recalled?: ReturnType<typeof previewOf>) {
    this.store.setState((state) => {
      const index = state.conversations.items.findIndex((item) => item.id === id);
      if (index < 0) return {};
      const conversation = state.conversations.items[index];
      if (conversation.lastMessage?.seq !== seq || !conversation.lastMessage) return {};
      const room = state.rooms[id];
      const remaining = room
        ? Object.values(room.messages)
            .filter((message) => !room.removed[message.id])
            .sort((a, b) => sequence(a.seq, b.seq))
            .at(-1)
        : undefined;
      const lastMessage = recalled
        ? { ...conversation.lastMessage, ...recalled }
        : remaining
          ? {
              seq: remaining.seq,
              senderId: remaining.sender?.id ?? null,
              ...previewOf(remaining),
              sentAt: remaining.sentAt,
            }
          : conversation.lastMessage;
      return {
        conversations: {
          ...state.conversations,
          items: state.conversations.items.map((item, at) =>
            at === index ? { ...item, lastMessage } : item,
          ),
        },
      };
    });
  }
  /** Marks the conversation read over the WebSocket: at most once a second, the last request wins. */
  markRead(id: string, seq: string) {
    if (!this.socket?.ready || seq === '0') return;
    const sent = this.readSentAt.get(id);
    const wait = sent === undefined ? 0 : 1000 - (Date.now() - sent);
    if (wait > 0) {
      this.readQueued.set(id, seq);
      if (!this.readTimers.has(id))
        this.readTimers.set(
          id,
          setTimeout(() => {
            this.readTimers.delete(id);
            const pending = this.readQueued.get(id);
            this.readQueued.delete(id);
            if (pending) this.markRead(id, pending);
          }, wait),
        );
      return;
    }
    this.readSentAt.set(id, Date.now());
    try {
      this.socket.send({
        type: 'markRead',
        id: crypto.randomUUID(),
        data: { conversationId: id, seq },
      });
    } catch {
      /* The reader position comes back with the read event once the connection returns. */
    }
  }
  private rejectedStorage() {
    const user = this.scope.store.getState().user?.id;
    try {
      return user ? { key: rejectedKey(user), storage: window.localStorage } : undefined;
    } catch {
      return undefined;
    }
  }
  private loadRejected(target: { key: string; storage: Storage }): Record<string, Intent> {
    try {
      const value: unknown = JSON.parse(target.storage.getItem(target.key) ?? '{}');
      return value && typeof value === 'object' ? (value as Record<string, Intent>) : {};
    } catch {
      return {};
    }
  }
  private saveRejected() {
    const target = this.rejectedStorage();
    if (!target) return;
    const current = Object.entries(this.store.getState().intents).filter(
      ([, intent]) => intent.status === 'failed' && intent.error === errors.NOT_FRIENDS,
    );
    const merged = Object.entries({ ...this.loadRejected(target), ...Object.fromEntries(current) });
    try {
      target.storage.setItem(
        target.key,
        JSON.stringify(Object.fromEntries(merged.slice(-REJECTED_LIMIT))),
      );
    } catch {
      /* Storage is optional; the rejected bubble remains for this page. */
    }
  }
  private restoreRejected(id: string) {
    const target = this.rejectedStorage();
    if (!target) return;
    const restored = Object.entries(this.loadRejected(target)).filter(
      ([key, intent]) =>
        intent?.frame?.data?.conversationId === id &&
        intent.error === errors.NOT_FRIENDS &&
        !this.store.getState().intents[key],
    );
    if (restored.length)
      this.store.setState((state) => ({
        intents: { ...state.intents, ...Object.fromEntries(restored) },
      }));
  }
  cancel(conversationId: string, turnId: string) {
    const requestId = crypto.randomUUID();
    if (!this.socket?.ready) return;
    try {
      this.socket.send({
        type: 'cancelTurn',
        id: requestId,
        data: { conversationId, turnId, reason: 'senderRequested' },
      });
      const timer = setTimeout(() => {
        this.cancellations.delete(requestId);
        this.failed(conversationId, new ApiError(0, errors.UNAVAILABLE));
      }, 10000);
      this.cancellations.set(requestId, { room: conversationId, timer });
    } catch {
      this.failed(conversationId, new ApiError(0, errors.UNAVAILABLE));
    }
  }
  sorted(id: string) {
    return Object.values(this.room(id)?.messages ?? {}).sort((a, b) => sequence(a.seq, b.seq));
  }
}
