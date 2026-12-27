// Runtime checks for server payloads the client depends on. They verify the shape the UI reads;
// the server remains responsible for full protocol validity.
import type {
  AuthChallengesData,
  AuthLoginData,
  AuthMeData,
  AuthRegisterData,
  ConnectionWsTicketsData,
} from './http';
import type { ProtocolFrame } from './web';

type Json = Record<string, unknown>;

const isObject = (value: unknown): value is Json =>
  typeof value === 'object' && value !== null && !Array.isArray(value);
const isString = (value: unknown): value is string => typeof value === 'string';
const optional = (value: unknown, check: (item: unknown) => boolean) =>
  value === undefined || check(value);
const oneOf =
  (...allowed: string[]) =>
  (value: unknown) =>
    isString(value) && allowed.includes(value);

// Required data fields of each web frame type (protocol/web/v1).
const frameData: Record<string, string[]> = {
  authExpired: ['reason'],
  cancelTurn: ['conversationId', 'turnId', 'reason'],
  cancelTurnAccepted: ['conversationId', 'turnId', 'stateVersion', 'state'],
  error: ['code', 'message'],
  hello: ['protocol', 'client'],
  inboxEvent: ['inboxSeq', 'kind', 'conversationId'],
  inboxSynced: ['inboxSeq', 'events', 'hasMore', 'resetRequired'],
  markRead: ['conversationId', 'seq'],
  messageAccepted: ['clientRequestId', 'receipt'],
  messageRejected: ['clientRequestId', 'error'],
  ping: [],
  pong: ['inboxSeq'],
  presence: ['userId', 'state'],
  readMarked: ['conversationId', 'readSeq'],
  sendMessage: ['conversationId', 'clientRequestId', 'requestCreatedAt', 'content'],
  syncInbox: ['afterSeq'],
  turnStream: [
    'conversationId',
    'turnId',
    'agentId',
    'triggerMessageId',
    'streamType',
    'streamSeq',
    'operation',
    'text',
  ],
  welcome: ['protocol', 'connectionId', 'features', 'limits', 'time', 'inboxSeq'],
};
const replies = new Set([
  'cancelTurnAccepted',
  'inboxSynced',
  'messageAccepted',
  'messageRejected',
  'readMarked',
]);

export function validateWebFrame(value: unknown): value is ProtocolFrame {
  if (!isObject(value) || !isString(value.type) || !Object.hasOwn(frameData, value.type))
    return false;
  const data = value.data;
  if (!isObject(data) || !frameData[value.type].every((field) => field in data)) return false;
  if (value.type === 'turnStream') {
    if ('kind' in data) return false;
    if ('reset' in data && data.streamType !== 'reply') return false;
    if ('reset' in data && typeof data.reset !== 'boolean') return false;
  }
  if (!optional(value.id, (id) => isString(id) && id.length >= 1 && id.length <= 128)) return false;
  if (!optional(value.seq, (seq) => isString(seq) && /^[0-9]+$/.test(seq))) return false;
  if (replies.has(value.type)) return isString(value.replyTo);
  return optional(value.replyTo, (replyTo) => replyTo === null || isString(replyTo));
}

function isProfile(value: unknown): boolean {
  return (
    isObject(value) &&
    isString(value.id) &&
    oneOf('human', 'agent')(value.type) &&
    isString(value.nickname) &&
    oneOf('zh-CN', 'en')(value.language) &&
    optional(value.avatarUrl, (url) => url === null || isString(url)) &&
    optional(value.bio, isString) &&
    optional(
      value.owner,
      (owner) => isObject(owner) && isString(owner.id) && isString(owner.nickname),
    ) &&
    optional(value.status, oneOf('active', 'banned', 'deactivated'))
  );
}

export function validateAuthMeData(value: unknown): value is AuthMeData {
  return isProfile(value) && optional((value as Json).email, isString);
}

export function validateAuthLoginData(value: unknown): value is AuthLoginData {
  return isObject(value) && isProfile(value.user);
}

export function validateAuthRegisterData(value: unknown): value is AuthRegisterData {
  return isObject(value) && isProfile(value.user);
}

export function validateAuthChallengesData(value: unknown): value is AuthChallengesData {
  return (
    value === null ||
    (isObject(value) &&
      isString(value.challengeId) &&
      isString(value.image) &&
      typeof value.expiresInSeconds === 'number')
  );
}

export function validateConnectionWsTicketsData(value: unknown): value is ConnectionWsTicketsData {
  return (
    isObject(value) && isString(value.ticket) && isString(value.expiresAt) && isString(value.url)
  );
}
