import { afterEach, beforeEach, it, expect, vi } from 'vitest';
import { emptyConversation, type ConversationState } from './model';
import { ChatController, canResend } from './controller';
import { ApiClient } from '../../shared/api';
import { SessionScope } from '../../shared/session';
import type { WebSocketClient } from '../../shared/ws';
import type { Conversation, Message } from '../../shared/protocol/common';
import type { WebInboxEventData, WebSendMessage } from '../../shared/protocol/web';
import { alice } from '../../test/fixtures';
type Sent = { type: string; id: string; data: Record<string, unknown> };
const conversation = (patch: Partial<Conversation> = {}): Conversation => ({
  id: '1',
  kind: 'direct',
  lastSeq: '5',
  readSeq: '5',
  unread: 0,
  lastMessage: null,
  ...patch,
});
const serverMessage = (patch: Partial<Message> = {}): Message => ({
  id: '100',
  conversationId: '1',
  seq: '6',
  kind: 'user',
  status: 'normal',
  sender: { id: '2', type: 'human' },
  sentAt: '2026-11-09 00:00:00',
  messageVersion: 1,
  content: { format: 'markdown', text: 'hi', mentions: [], attachments: [] },
  ...patch,
});
const event = (kind: WebInboxEventData['kind'], patch: Partial<WebInboxEventData> = {}) =>
  ({ inboxSeq: '1', kind, conversationId: '1', ...patch }) as WebInboxEventData;
const content = (text = 'hello'): WebSendMessage['data']['content'] => ({
  format: 'markdown',
  text,
  mentions: [],
  attachmentIds: [],
});
function roomState(patch: Partial<ConversationState> = {}): ConversationState {
  return { ...emptyConversation(), loading: false, ...patch };
}
function setup(agentsChanged = vi.fn()) {
  const scope = new SessionScope();
  scope.accept(0, alice);
  const api = new ApiClient(scope);
  const chat = new ChatController(api, scope, undefined, agentsChanged);
  const socket = { ready: true, send: vi.fn<(frame: Sent) => void>(), request: vi.fn() };
  chat.attach(socket as unknown as WebSocketClient);
  const sent = () =>
    socket.send.mock.calls.map(([frame]) => {
      const f = frame as unknown as {
        type: string;
        data: { clientRequestId?: string; seq?: string; conversationId?: string };
      };
      return { type: f.type, data: f.data };
    });
  return { chat, socket, scope, api, sent, agentsChanged };
}
beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
});
afterEach(() => {
  vi.useRealTimers();
  localStorage.clear();
  vi.restoreAllMocks();
});
it('blocks locally decidable sends before anything leaves the page', () => {
  const { chat, socket } = setup();
  expect(() => chat.send('1', content(''))).toThrow();
  expect(() => chat.send('1', { ...content('x'.repeat(16001)), attachmentIds: ['1'] })).toThrow();
  expect(() =>
    chat.send('1', {
      ...content('a'),
      attachmentIds: ['1', '2', '3', '4', '5', '6'],
    }),
  ).toThrow();
  expect(socket.send).not.toHaveBeenCalled();
  chat.clear();
});
it('refreshes Agent data only for Agent lifecycle notices', () => {
  const { chat, agentsChanged } = setup();
  chat.event(
    event('messageCreated', {
      message: serverMessage({
        kind: 'system',
        sender: undefined,
        content: { type: 'agentCreated', params: { agentId: '3' } },
      }),
    }),
  );
  expect(agentsChanged).toHaveBeenCalledTimes(1);
  chat.event(
    event('messageCreated', {
      message: serverMessage({
        kind: 'system',
        sender: undefined,
        content: { type: 'friendRequestCreated', params: {} },
      }),
    }),
  );
  expect(agentsChanged).toHaveBeenCalledTimes(1);
  chat.event(
    event('messageCreated', {
      message: serverMessage({
        kind: 'system',
        sender: undefined,
        content: { type: 'agentBanned', params: { reason: 'test' } },
      }),
    }),
  );
  expect(agentsChanged).toHaveBeenCalledTimes(2);
  chat.clear();
});
it('places the accepted bubble by its receipt and replaces it with the server message', async () => {
  const { chat, socket } = setup();
  chat.store.setState({ rooms: { '1': roomState() }, active: '1' });
  const key = chat.send('1', content());
  const frame = socket.send.mock.calls[0][0] as unknown as {
    id: string;
    data: { clientRequestId: string };
  };
  expect(frame.data.clientRequestId).toBe(key);
  const waiting = chat.waitForSend(key);
  chat.frame(
    {
      type: 'messageAccepted',
      replyTo: key,
      data: {
        clientRequestId: key,
        receipt: { messageId: '100', seq: '6', sentAt: '2026-11-09 00:00:01' },
      },
    },
    16000,
  );
  await expect(waiting).resolves.toBeUndefined();
  expect(chat.store.getState().intents[key]).toMatchObject({
    status: 'pending',
    message: { id: '100', seq: '6', sentAt: '2026-11-09 00:00:01' },
  });
  chat.event(event('messageCreated', { clientRequestId: key, message: serverMessage() }));
  // The receipt and the event describe one message: exactly one bubble remains.
  expect(chat.store.getState().intents).toEqual({});
  expect(chat.store.getState().rooms['1'].messages['100']).toMatchObject({ seq: '6' });
  chat.clear();
});
it('handles the server message arriving before its receipt as the same single bubble', () => {
  const { chat, socket } = setup();
  chat.store.setState({ rooms: { '1': roomState() }, active: '1' });
  const key = chat.send('1', content());
  const frame = socket.send.mock.calls[0][0] as unknown as { id: string };
  chat.event(event('messageCreated', { clientRequestId: key, message: serverMessage() }));
  expect(chat.store.getState().intents).toEqual({});
  expect(chat.store.getState().accepted[key]).toBe(true);
  expect(chat.store.getState().rooms['1'].messages['100']).toBeDefined();
  chat.frame(
    {
      type: 'messageAccepted',
      replyTo: frame.id,
      data: {
        clientRequestId: key,
        receipt: { messageId: '100', seq: '6', sentAt: '2026-11-09 00:00:01' },
      },
    },
    16000,
  );
  expect(chat.store.getState().intents).toEqual({});
  chat.clear();
});
it('matches a forward receipt even when the event carries no request id', () => {
  const { chat } = setup();
  chat.store.setState({ rooms: { '1': roomState() }, active: '1' });
  const key = chat.send('1', {
    ...content(''),
    forward: { conversationId: '9', messageIds: ['55'], mode: 'merged' },
  });
  chat.frame(
    {
      type: 'messageAccepted',
      replyTo: key,
      data: {
        clientRequestId: key,
        receipt: { messageId: '100', seq: '6', sentAt: '2026-11-09 00:00:01' },
      },
    },
    16000,
  );
  // The forwarded content is generated by the server; its event replaces the local bubble.
  chat.event(
    event('messageCreated', {
      message: serverMessage({ sender: { id: alice.id, type: 'human' } }),
    }),
  );
  expect(chat.store.getState().intents).toEqual({});
  expect(chat.store.getState().rooms['1'].messages['100']).toBeDefined();
  chat.clear();
});
it('resends an unconfirmed send exactly once with the same request and then asks the user', async () => {
  const { chat, sent } = setup();
  chat.store.setState({ rooms: { '1': roomState() }, active: '1' });
  const key = chat.send('1', content());
  await vi.advanceTimersByTimeAsync(10000);
  expect(sent()).toHaveLength(2);
  expect(sent()[1].data.clientRequestId).toBe(key);
  expect(sent()[0]).toEqual(sent()[1]);
  await vi.advanceTimersByTimeAsync(10000);
  expect(chat.store.getState().intents[key].status).toBe('unconfirmed');
  chat.resend(key);
  expect(sent()).toHaveLength(3);
  expect(sent()[2].data.clientRequestId).toBe(key);
  await vi.advanceTimersByTimeAsync(10000);
  expect(chat.store.getState().intents[key].status).toBe('unconfirmed');
  chat.clear();
});
it('resends a send the server could not check as soon as a pong shows it can again', async () => {
  const { chat, socket, sent } = setup();
  const probe = vi.fn();
  Object.assign(socket, { probe });
  chat.store.setState({ rooms: { '1': roomState() }, active: '1' });
  const key = chat.send('1', content());
  const id = (socket.send.mock.calls[0][0] as unknown as { id: string }).id;
  const unavailable = {
    type: 'error' as const,
    replyTo: id,
    data: { code: 10002, message: 'Authentication is temporarily unavailable' },
  };
  chat.frame(unavailable, 16000);
  await vi.advanceTimersByTimeAsync(1200);
  expect(probe).toHaveBeenCalledTimes(2);
  expect(sent()).toHaveLength(1);
  chat.serviceAvailable();
  expect(sent()).toHaveLength(2);
  expect(sent()[1]).toEqual(sent()[0]);
  await vi.advanceTimersByTimeAsync(2000);
  expect(probe).toHaveBeenCalledTimes(2);
  // That was its one automatic resend: refused again, it waits for its receipt and then asks the user.
  chat.frame(unavailable, 16000);
  chat.serviceAvailable();
  await vi.advanceTimersByTimeAsync(10000);
  expect(sent()).toHaveLength(2);
  expect(chat.store.getState().intents[key].status).toBe('unconfirmed');
  chat.clear();
});
it('verifies a pending send once after a reconnect and never twice', async () => {
  const { chat, sent } = setup();
  chat.store.setState({ rooms: { '1': roomState() }, active: '1' });
  chat.send('1', content());
  chat.disconnected();
  chat.connected();
  expect(sent()).toHaveLength(2);
  chat.disconnected();
  chat.connected();
  expect(sent()).toHaveLength(2);
  await vi.advanceTimersByTimeAsync(10000);
  expect(Object.values(chat.store.getState().intents)[0].status).toBe('unconfirmed');
  chat.clear();
});
it('keeps a send the peer refused, and offers resending only for errors a resend can solve', () => {
  localStorage.clear();
  const first = setup();
  first.chat.store.setState({ rooms: { '1': roomState() }, active: '1' });
  first.chat.send('1', content('still there?'));
  const frame = first.socket.send.mock.calls[0][0] as unknown as {
    id: string;
    data: { clientRequestId: string };
  };
  first.chat.frame(
    {
      type: 'messageRejected',
      replyTo: frame.id,
      data: {
        clientRequestId: frame.data.clientRequestId,
        error: { code: 20013, message: 'not friends' },
      },
    },
    16000,
  );
  expect(first.chat.store.getState().intents[frame.id]).toMatchObject({
    status: 'failed',
    error: 20013,
  });
  first.chat.clear();
  const reloaded = setup();
  vi.spyOn(ApiClient.prototype, 'request').mockReturnValue(new Promise(() => {}));
  void reloaded.chat.activate('1');
  const restored = reloaded.chat.store.getState().intents[frame.id];
  expect(restored).toMatchObject({ status: 'failed', error: 20013 });
  expect(restored.frame.data.content.text).toBe('still there?');
  reloaded.chat.discard(frame.id);
  expect(reloaded.chat.store.getState().intents).toEqual({});
  expect(canResend(20013)).toBe(false);
  expect(canResend(10009)).toBe(false);
  expect(canResend(30002)).toBe(false);
  expect(canResend(10006)).toBe(true);
  expect(canResend(undefined)).toBe(false);
  reloaded.chat.clear();
});
it('verifies an uncertain send once, then refuses to reissue one older than a day', async () => {
  const { chat, socket, sent } = setup();
  const key = chat.send('1', content());
  await vi.advanceTimersByTimeAsync(86400001);
  // The automatic verification ran at ten seconds and gave up; nothing sends again on its own.
  expect(sent()).toHaveLength(2);
  expect(chat.store.getState().intents[key].status).toBe('unconfirmed');
  chat.resend(key);
  expect(sent()).toHaveLength(2);
  expect(chat.store.getState().intents[key]).toMatchObject({ status: 'failed', error: 10014 });
  socket.ready = false;
  expect(() => chat.send('1', content('no'))).toThrow();
  chat.clear();
});
it('applies every event to local state without an HTTP request', async () => {
  const { chat, api } = setup();
  const request = vi.spyOn(api, 'request');
  chat.store.setState({
    active: '1',
    conversations: {
      items: [
        conversation({
          lastMessage: {
            seq: '5',
            senderId: '2',
            kind: 'user',
            status: 'normal',
            preview: 'old',
            sentAt: '2026-11-09 00:00:00',
          },
          hasUnreadMention: true,
        }),
      ],
      nextCursor: null,
    },
    rooms: { '1': roomState() },
  });
  chat.event(event('messageCreated', { message: serverMessage() }));
  expect(request).not.toHaveBeenCalled();
  const listed = chat.store.getState().conversations.items[0];
  expect(listed).toMatchObject({
    lastSeq: '6',
    unread: 1,
    lastMessage: { seq: '6', kind: 'user', status: 'normal', preview: 'hi' },
  });
  expect(chat.store.getState().rooms['1'].through).toBe('6');
  chat.event(event('read', { readSeq: '6' }));
  expect(request).not.toHaveBeenCalled();
  expect(chat.store.getState().conversations.items[0]).toMatchObject({ unread: 0 });
  expect(chat.store.getState().conversations.items[0].hasUnreadMention).toBeUndefined();
  chat.event(
    event('messageUpdated', {
      messageId: '100',
      message: serverMessage({ status: 'recalled', messageVersion: 2 }),
    }),
  );
  expect(request).not.toHaveBeenCalled();
  expect(chat.store.getState().rooms['1'].messages['100'].status).toBe('recalled');
  expect(chat.store.getState().conversations.items[0].lastMessage).toMatchObject({
    kind: 'user',
    status: 'recalled',
    preview: '',
  });
  chat.event(
    event('turnUpdated', {
      turnId: '900',
      turn: {
        conversationId: '1',
        turnId: '900',
        agentId: '7',
        triggerMessageId: '100',
        state: 'processing',
        stateVersion: 1,
      },
    }),
  );
  expect(request).not.toHaveBeenCalled();
  expect(chat.store.getState().rooms['1'].turns['900']).toMatchObject({ state: 'processing' });
  chat.event(event('messageRemoved', { messageId: '100' }));
  expect(request).not.toHaveBeenCalled();
  expect(chat.store.getState().rooms['1'].messages['100']).toBeUndefined();
  chat.event(
    event('conversationUpdated', {
      conversation: conversation({ name: 'Renamed', unread: 0 }),
    }),
  );
  expect(request).not.toHaveBeenCalled();
  expect(chat.store.getState().conversations.items[0]).toMatchObject({ name: 'Renamed' });
  chat.event(event('hidden', { hiddenAtSeq: '6' }));
  expect(request).not.toHaveBeenCalled();
  expect(chat.store.getState().conversations.items).toHaveLength(0);
  chat.clear();
});
it('fetches the summary of a conversation the page never listed, once', async () => {
  const { chat, api } = setup();
  const request = vi
    .spyOn(api, 'request')
    .mockResolvedValue(conversation({ id: '9', lastSeq: '30', unread: 2 }));
  chat.event(
    event('messageCreated', {
      conversationId: '9',
      message: serverMessage({ conversationId: '9', seq: '30' }),
    }),
  );
  await vi.advanceTimersByTimeAsync(0);
  expect(request).toHaveBeenCalledTimes(1);
  expect(request).toHaveBeenCalledWith('/api/v1/conversations/9', { active: true });
  expect(chat.store.getState().conversations.items[0]).toMatchObject({ id: '9', lastSeq: '30' });
  chat.clear();
});
it('lists a new conversation from the summary its first message carries, without fetching', async () => {
  const { chat, api } = setup();
  const request = vi.spyOn(api, 'request');
  const summary = conversation({
    id: '9',
    lastSeq: '1',
    readSeq: '0',
    unread: 1,
    peer: { id: '2', type: 'human', nickname: 'Bob', remark: 'Bobby' },
  });
  chat.event(
    event('messageCreated', {
      conversationId: '9',
      message: serverMessage({ conversationId: '9', seq: '1' }),
      conversation: summary,
    }),
  );
  await vi.advanceTimersByTimeAsync(0);
  expect(request).not.toHaveBeenCalled();
  expect(chat.store.getState().conversations.items).toEqual([summary]);
  // A listed conversation takes the message as before; the summary does not replace it.
  chat.event(
    event('messageCreated', {
      conversationId: '9',
      message: serverMessage({ id: '101', conversationId: '9', seq: '2' }),
      conversation: { ...summary, lastSeq: '0' },
    }),
  );
  expect(chat.store.getState().conversations.items[0]).toMatchObject({
    id: '9',
    lastSeq: '2',
    unread: 2,
  });
  expect(request).not.toHaveBeenCalled();
  chat.clear();
});
it('counts a message for the reader who watches the bottom as read', () => {
  const { chat, sent } = setup();
  chat.store.setState({
    active: '1',
    conversations: { items: [conversation()], nextCursor: null },
    rooms: { '1': roomState() },
  });
  chat.scroll('1', true);
  chat.event(event('messageCreated', { message: serverMessage() }));
  const listed = chat.store.getState().conversations.items[0];
  expect(listed).toMatchObject({ unread: 0, readSeq: '6' });
  expect(sent()).toEqual([{ type: 'markRead', data: { conversationId: '1', seq: '6' } }]);
  chat.clear();
});
it('adds one unread for another person message across a skipped seq and stops at 100', () => {
  const { chat } = setup();
  chat.store.setState({
    conversations: {
      items: [conversation({ lastSeq: '3', readSeq: '3', unread: 0 })],
      nextCursor: null,
    },
  });
  // Sequence numbers may skip: 3 to 9 is one new message, not six.
  chat.event(event('messageCreated', { message: serverMessage({ seq: '9' }) }));
  expect(chat.store.getState().conversations.items[0]).toMatchObject({ lastSeq: '9', unread: 1 });
  chat.store.setState({
    conversations: {
      items: [conversation({ lastSeq: '9', readSeq: '3', unread: 100 })],
      nextCursor: null,
    },
  });
  chat.event(event('messageCreated', { message: serverMessage({ id: '102', seq: '12' }) }));
  expect(chat.store.getState().conversations.items[0]).toMatchObject({ unread: 100 });
  chat.clear();
});
it('advances the read position of an arriving own message without counting it unread', () => {
  const { chat } = setup();
  chat.store.setState({
    conversations: {
      items: [conversation({ unread: 2, readSeq: '3' })],
      nextCursor: null,
    },
    rooms: { '1': roomState() },
  });
  chat.event(
    event('messageCreated', {
      message: serverMessage({ sender: { id: alice.id, type: 'human' }, seq: '6' }),
    }),
  );
  // The server advances the sender's own read position too, so nothing stays unread.
  expect(chat.store.getState().conversations.items[0]).toMatchObject({ unread: 0, readSeq: '6' });
  chat.clear();
});
it('carries kind and status in the list preview of a system event message', () => {
  const { chat } = setup();
  chat.store.setState({
    conversations: { items: [conversation()], nextCursor: null },
    rooms: { '1': roomState() },
  });
  chat.event(
    event('messageCreated', {
      message: {
        ...serverMessage(),
        id: '101',
        seq: '7',
        kind: 'system',
        // The wire omits the sender of a system message entirely.
        sender: undefined,
        content: { type: 'memberJoined', params: {} },
      },
    }),
  );
  expect(chat.store.getState().conversations.items[0].lastMessage).toMatchObject({
    seq: '7',
    kind: 'system',
    status: 'normal',
    preview: 'memberJoined',
  });
  chat.clear();
});
it('merges a replayed old message without disturbing the list', () => {
  const { chat } = setup();
  chat.store.setState({
    conversations: {
      items: [
        conversation({
          lastSeq: '10',
          unread: 5,
          readSeq: '5',
          lastMessage: {
            seq: '10',
            senderId: '2',
            kind: 'user',
            status: 'normal',
            preview: 'newest',
            sentAt: '2026-11-09 00:00:00',
          },
        }),
      ],
      nextCursor: null,
    },
    rooms: { '1': roomState({ through: '10' }) },
  });
  chat.event(
    event('messageCreated', {
      message: serverMessage({ id: '90', seq: '9' }),
    }),
    true,
  );
  expect(chat.store.getState().rooms['1'].messages['90']).toBeDefined();
  expect(chat.store.getState().rooms['1'].through).toBe('10');
  const listed = chat.store.getState().conversations.items;
  expect(listed).toHaveLength(1);
  expect(listed[0]).toMatchObject({ lastSeq: '10', unread: 5, lastMessage: { seq: '10' } });
  chat.clear();
});
it('keeps turn state when a message update arrives without agentTurns', () => {
  const { chat } = setup();
  const turn = {
    conversationId: '1',
    turnId: '900',
    agentId: '7',
    triggerMessageId: '100',
    state: 'queued' as const,
    stateVersion: 1,
  };
  chat.store.setState({
    rooms: {
      '1': roomState({
        messages: { '100': serverMessage({ agentTurns: [turn] }) },
        turns: { '900': turn },
      }),
    },
  });
  chat.event(
    event('messageUpdated', {
      messageId: '100',
      message: serverMessage({ messageVersion: 2 }),
    }),
  );
  expect(chat.store.getState().rooms['1'].turns['900']).toMatchObject({ state: 'queued' });
  chat.clear();
});
it('throttles markRead to one frame a second and always sends the last position', () => {
  const { chat, sent } = setup();
  chat.markRead('1', '6');
  chat.markRead('1', '7');
  chat.markRead('1', '8');
  expect(sent()).toEqual([{ type: 'markRead', data: { conversationId: '1', seq: '6' } }]);
  vi.advanceTimersByTime(1000);
  expect(sent()).toHaveLength(2);
  expect(sent()[1].data.seq).toBe('8');
  chat.markRead('1', '9');
  expect(sent()).toHaveLength(2);
  vi.advanceTimersByTime(1000);
  expect(sent()).toHaveLength(3);
  expect(sent()[2].data.seq).toBe('9');
  chat.clear();
});
it('moves a reader to an older unread message and clears the mention flag once caught up', () => {
  const { chat } = setup();
  chat.store.setState({
    conversations: {
      items: [
        conversation({
          lastSeq: '10',
          readSeq: '4',
          unread: 6,
          hasUnreadMention: true,
        }),
      ],
      nextCursor: null,
    },
  });
  chat.event(event('read', { readSeq: '7', unread: 3 }));
  expect(chat.store.getState().conversations.items[0]).toMatchObject({ unread: 3 });
  expect(chat.store.getState().conversations.items[0].hasUnreadMention).toBe(true);
  chat.event(event('read', { readSeq: '10', unread: 0 }));
  expect(chat.store.getState().conversations.items[0]).toMatchObject({ unread: 0 });
  expect(chat.store.getState().conversations.items[0].hasUnreadMention).toBeUndefined();
  chat.clear();
});
it('hides the conversation and drops the open room when membership ends', () => {
  const { chat } = setup();
  chat.store.setState({
    active: '1',
    conversations: { items: [conversation()], nextCursor: null },
    rooms: { '1': roomState({ through: '9' }) },
    drafts: { '1': 'keep? no' },
  });
  chat.event(event('conversationUpdated', { conversation: null }));
  expect(chat.store.getState().conversations.items).toHaveLength(0);
  expect(chat.store.getState().rooms['1'].error).toBeDefined();
  expect(chat.store.getState().drafts['1']).toBeUndefined();
  chat.clear();
});
it('reloads the list and the open room on reset and keeps drafts and unconfirmed sends', async () => {
  const { chat, api, sent } = setup();
  const page = {
    items: [serverMessage()],
    nextCursor: null,
    range: { fromSeq: '1', toSeq: '20' },
    hasMore: false,
    visibleFromSeq: '1',
    expiredBeforeSeq: null,
  };
  const request = vi
    .spyOn(api, 'request')
    .mockResolvedValueOnce({ items: [conversation()], nextCursor: null })
    .mockResolvedValueOnce(page);
  const key = chat.send('1', content());
  chat.store.setState({
    active: '1',
    rooms: {
      '1': roomState({ through: '5' }),
      '2': roomState({ through: '3', messages: { '50': serverMessage({ conversationId: '2' }) } }),
    },
    conversations: {
      items: [conversation(), conversation({ id: '2' })],
      nextCursor: 'later',
    },
    drafts: { '2': 'draft stays' },
  });
  await chat.reset();
  expect(request).toHaveBeenCalledTimes(2);
  expect(request.mock.calls[0][0]).toBe('/api/v1/conversations?limit=50');
  expect(request.mock.calls[1][0]).toBe('/api/v1/conversations/1/messages?limit=50');
  const state = chat.store.getState();
  expect(Object.keys(state.rooms)).toEqual(['1']);
  expect(state.rooms['1'].through).toBe('20');
  expect(state.rooms['1'].messages['100']).toBeDefined();
  expect(state.conversations.items).toEqual([conversation()]);
  expect(state.drafts['2']).toBe('draft stays');
  expect(state.intents[key]).toBeDefined();
  // The reset is also a reconnect: the unconfirmed send gets its one verification.
  expect(sent()).toHaveLength(2);
  expect(sent()[1].data.clientRequestId).toBe(key);
  expect(sent()[0]).toEqual(sent()[1]);
  chat.clear();
});
it('ignores an old login initial-load failure after the same room opens under a new login', async () => {
  const scope = new SessionScope();
  scope.accept(0, alice);
  const api = new ApiClient(scope);
  const chat = new ChatController(api, scope);
  let reject!: (e: Error) => void;
  const pending = new Promise<never>((_, r) => {
    reject = r;
  });
  vi.spyOn(api, 'request')
    .mockReturnValueOnce(pending)
    .mockResolvedValueOnce({
      items: [],
      range: { toSeq: '5' },
      visibleFromSeq: '1',
      expiredBeforeSeq: null,
      nextCursor: null,
      hasMore: false,
    });
  const first = chat.activate('1');
  scope.begin();
  chat.clear();
  scope.accept(scope.generation, alice);
  await chat.activate('1');
  reject(new Error('old request'));
  await first;
  expect(chat.store.getState().rooms['1'].error).toBeUndefined();
  expect(chat.store.getState().rooms['1'].through).toBe('5');
  chat.clear();
});
it('retries a failed initial history load instead of keeping an empty broken room', async () => {
  const scope = new SessionScope();
  scope.accept(0, alice);
  const api = new ApiClient(scope);
  const chat = new ChatController(api, scope);
  const request = vi
    .spyOn(api, 'request')
    .mockRejectedValueOnce(new Error('offline'))
    .mockResolvedValueOnce({
      items: [],
      range: { toSeq: '5' },
      visibleFromSeq: '1',
      expiredBeforeSeq: null,
      nextCursor: null,
      hasMore: false,
    });
  await chat.activate('1');
  await chat.activate('1');
  expect(request).toHaveBeenCalledTimes(2);
  expect(chat.store.getState().rooms['1'].through).toBe('5');
  chat.clear();
});
it('evicts inactive histories after five minutes but retains the active room', async () => {
  const { chat } = setup();
  chat.store.setState({
    rooms: { '1': roomState({ through: '1', visibleFrom: '1' }) },
    active: '1',
  });
  chat.leave('1');
  await vi.advanceTimersByTimeAsync(299999);
  expect(chat.store.getState().rooms['1']).toBeDefined();
  await vi.advanceTimersByTimeAsync(1);
  expect(chat.store.getState().rooms['1']).toBeUndefined();
  chat.clear();
});
it('correlates stop rejection without claiming the local process has stopped', () => {
  const { chat, socket } = setup();
  chat.store.setState({ rooms: { '1': roomState() } });
  chat.cancel('1', '20');
  const frame = socket.send.mock.calls[0][0] as unknown as { id: string };
  chat.frame(
    { type: 'error', replyTo: frame.id, data: { code: 30008, message: 'not sender' } },
    16000,
  );
  expect(chat.store.getState().rooms['1'].error).toMatchObject({ code: 30008 });
  expect(chat.store.getState().rooms['1'].turns).toEqual({});
  chat.clear();
});
it('loads missing search context without advancing the read watermark and rejects inaccessible hits', async () => {
  const scope = new SessionScope();
  scope.accept(0, alice);
  const api = new ApiClient(scope);
  const chat = new ChatController(api, scope);
  chat.store.setState({ active: '1', rooms: { '1': roomState({ through: '100' }) } });
  const request = vi
    .spyOn(api, 'request')
    .mockResolvedValueOnce({
      items: [
        {
          id: '10',
          conversationId: '1',
          seq: '20',
          status: 'normal',
          kind: 'user',
          messageVersion: 1,
        },
      ],
    })
    .mockResolvedValueOnce({ items: [] });
  expect(await chat.locate('1', '10', '20')).toBe(true);
  expect(request.mock.calls[0][0]).toContain('beforeSeq=21');
  expect(chat.store.getState().rooms['1'].through).toBe('100');
  expect(chat.store.getState().location?.messageId).toBe('10');
  await expect(chat.locate('1', '11', '21')).rejects.toMatchObject({ code: 10005 });
  chat.clear();
});
it('merges what later records add about a user without dropping fields they omit', () => {
  const { chat } = setup();
  // The conversation list knows only the peer's nickname; a member or friend list later brings
  // the full profile under the same nickname.
  chat.remember({ id: '2', type: 'human', nickname: 'Ada' });
  chat.remember({
    id: '2',
    type: 'human',
    nickname: 'Ada',
    language: 'en',
    avatarUrl: '/files/ada.png',
    bio: 'builder',
  });
  expect(chat.profile('2')).toMatchObject({
    nickname: 'Ada',
    avatarUrl: '/files/ada.png',
    bio: 'builder',
  });
  // A changed avatar under an unchanged nickname is still a change.
  chat.remember({ id: '2', type: 'human', nickname: 'Ada', avatarUrl: '/files/ada-2.png' });
  expect(chat.profile('2')?.avatarUrl).toBe('/files/ada-2.png');
  // A bare sender ID must not erase what is known, and a message sender never carries a nickname.
  chat.remember({ id: '2', type: 'human' });
  expect(chat.profile('2')).toMatchObject({
    nickname: 'Ada',
    avatarUrl: '/files/ada-2.png',
    bio: 'builder',
  });
  // The store is not rewritten when nothing changed.
  const before = chat.store.getState().profiles;
  chat.remember({ id: '2', type: 'human', nickname: 'Ada', avatarUrl: '/files/ada-2.png' });
  expect(chat.store.getState().profiles).toBe(before);
  chat.clear();
});
it('updates listed conversation peers when a remembered profile is renamed', () => {
  const { chat } = setup();
  chat.store.setState({
    conversations: {
      items: [
        conversation({
          peer: { id: '2', type: 'agent', nickname: 'Old codex', remark: 'Codex helper' },
        }),
      ],
      nextCursor: null,
    },
  });

  chat.remember({
    id: '2',
    type: 'agent',
    nickname: 'codex',
    avatarUrl: '/files/new.png',
  });

  expect(chat.store.getState().profiles['2']).toMatchObject({
    nickname: 'codex',
    avatarUrl: '/files/new.png',
  });
  expect(chat.store.getState().conversations.items[0].peer).toMatchObject({
    nickname: 'codex',
    remark: 'Codex helper',
  });
  chat.clear();
});
