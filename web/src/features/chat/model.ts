import type { Message, Turn, UserContent, SystemContent } from '../../shared/protocol/common';
import type { WebTurnStream, WebSendMessage } from '../../shared/protocol/web';
export type Intent = {
  frame: WebSendMessage;
  status: 'pending' | 'unconfirmed' | 'failed';
  error?: number;
  /** Local send time; the spinner appears only after the first second without a receipt. */
  createdAt: number;
  /** Automatic re-verification happens at most once per request. */
  autoResent?: boolean;
  /** Receipt for the local bubble; the sender's own event replaces it with the server message. */
  message?: { id: string; seq: string; sentAt: string };
};
/** One row of the timeline: a server message, or a local send placed by its receipt's seq. */
export type TimelineEntry = { key: string; seq: string; message?: Message; intent?: Intent };
type Stream = { seq: string; text: string; gap: boolean };
export type ConversationState = {
  messages: Record<string, Message>;
  turns: Record<string, Turn>;
  streams: Record<string, Partial<Record<'reply' | 'thinking', Stream>>>;
  /** Messages the viewer deleted for themselves; a later event must not bring them back. */
  removed: Record<string, true>;
  /** The newest conversation seq this page has loaded or received. */
  through: string;
  visibleFrom: string;
  expiredBefore: string | null;
  olderCursor: string | null;
  hasOlder: boolean;
  loading: boolean;
  error?: unknown;
  /** Bumped when a message is added, removed or replaced; the timeline resorts only then. */
  revision: number;
  /** Bumped when a streaming fragment arrives; the message list itself is untouched. */
  streamRevision: number;
};
export const emptyConversation = (): ConversationState => ({
  messages: {},
  turns: {},
  streams: {},
  removed: {},
  through: '0',
  visibleFrom: '0',
  expiredBefore: null,
  olderCursor: null,
  hasOlder: false,
  loading: true,
  revision: 0,
  streamRevision: 0,
});
export const terminal = (turn: Turn) => !['queued', 'processing'].includes(turn.state);
export const sequence = (a: string, b: string) =>
  BigInt(a) < BigInt(b) ? -1 : BigInt(a) > BigInt(b) ? 1 : 0;
export function userContent(message: Message): UserContent | undefined {
  const content = message.content;
  return message.kind === 'user' &&
    message.status === 'normal' &&
    content &&
    typeof content === 'object' &&
    'format' in content &&
    content.format === 'markdown'
    ? (content as UserContent)
    : undefined;
}
export function systemContent(message: Message): SystemContent | undefined {
  return message.kind === 'system' && message.status === 'normal'
    ? (message.content as SystemContent)
    : undefined;
}
export function putTurn(state: ConversationState, turn: Turn) {
  const old = state.turns[turn.turnId];
  if (old && (old.stateVersion >= turn.stateVersion || (terminal(old) && !terminal(turn)))) return;
  state.turns[turn.turnId] = turn;
  if (terminal(turn) && turn.state !== 'cancelled') delete state.streams[turn.turnId];
}
export function putMessage(state: ConversationState, message: Message) {
  if (state.removed[message.id]) return;
  // Turn state has its own version and can advance without a message edit; an event without
  // agentTurns must never clear what earlier events or pages established.
  for (const turn of message.agentTurns ?? []) putTurn(state, turn);
  const old = state.messages[message.id];
  if (
    old &&
    (old.messageVersion > message.messageVersion ||
      (old.status === 'recalled' && message.status !== 'recalled'))
  )
    return;
  state.messages[message.id] = message;
  if (message.turn) delete state.streams[message.turn.id];
  state.revision++;
}
export function removeMessage(state: ConversationState, messageId: string) {
  if (!state.messages[messageId]) return;
  delete state.messages[messageId];
  state.removed[messageId] = true;
  state.revision++;
}
export function advanceThrough(state: ConversationState, seq: string) {
  if (sequence(seq, state.through) > 0) state.through = seq;
}
export function mergeStream(
  state: ConversationState,
  data: WebTurnStream['data'],
  maxReply: number,
) {
  const turn = state.turns[data.turnId];
  if (
    (turn && terminal(turn)) ||
    Object.values(state.messages).some((m) => m.turn?.id === data.turnId)
  )
    return;
  const kinds = (state.streams[data.turnId] ??= {});
  const old = kinds[data.streamType];
  if (old && sequence(data.streamSeq, old.seq) <= 0) return;
  const max = data.streamType === 'reply' ? maxReply : 65536;
  const text =
    data.reset || data.operation === 'replace' ? data.text : (old?.text ?? '') + data.text;
  kinds[data.streamType] = {
    seq: data.streamSeq,
    text: Array.from(text).slice(0, max).join(''),
    gap:
      data.operation === 'replace'
        ? false
        : (old?.gap ?? false) || BigInt(data.streamSeq) !== BigInt(old?.seq ?? '0') + 1n,
  };
  // A fragment changes no message, so the timeline keeps its sorted list.
  state.streamRevision++;
}
/** Which collections of a conversation a change touches; the others stay shared. */
export type Slice = 'streams' | 'all';
export function copyState(state: ConversationState, slice: Slice = 'all'): ConversationState {
  if (slice === 'streams')
    // A streaming fragment touches nothing but the streams; the message list keeps its identity
    // so the timeline does not resort on every fragment.
    return {
      ...state,
      streams: Object.fromEntries(Object.entries(state.streams).map(([k, v]) => [k, { ...v }])),
    };
  return {
    ...state,
    messages: { ...state.messages },
    turns: { ...state.turns },
    streams: Object.fromEntries(Object.entries(state.streams).map(([k, v]) => [k, { ...v }])),
    removed: { ...state.removed },
  };
}

export function conversationName(
  conversation: { name?: string; peer?: { nickname: string; remark?: string | null } },
  fallback: string,
) {
  return conversation.name || conversation.peer?.remark || conversation.peer?.nickname || fallback;
}

/** Conversation-list text, localized from the summary's kind and status, never from the wire. */
export function lastMessagePreview(
  last: { kind: 'user' | 'system'; status: 'normal' | 'recalled'; preview: string },
  t: (key: string, options?: Record<string, unknown>) => string,
) {
  if (last.status === 'recalled') return t('Message recalled');
  if (last.kind === 'system') {
    const text = t(`system.${last.preview}`, { defaultValue: '' });
    return text && !text.includes('{{') ? text : t('chat.system');
  }
  return last.preview;
}
