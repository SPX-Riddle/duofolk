import assert from 'node:assert/strict';
import test from 'node:test';
import path from 'node:path';
import { createValidators, root, readJson, jsonFiles } from './validation.mjs';

const validators = createValidators();
const example = name => readJson(path.join(root, 'examples', `${name}.json`));
const valid = (schema, value, options) => assert.deepEqual(validators.validate(`${schema}.schema.json`, value, options), []);
const invalid = (schema, value, options) => assert.notEqual(validators.validate(`${schema}.schema.json`, value, options).length, 0);

test('quoted and forwarded sends preserve v1 compatibility and reject ambiguous sources', () => {
  const value = example('web/v1/send-message');
  value.data.content.quoteMessageId = '5001';
  valid('web/v1/send-message', value);
  value.data.content.forward = { conversationId: '4201', messageIds: ['5001'], mode: 'individual' };
  invalid('web/v1/send-message', value);
  delete value.data.content.quoteMessageId;
  value.data.content.mentions = [];
  value.data.content.attachmentIds = [];
  valid('web/v1/send-message', value);
  value.data.content.forward.messageIds.push('5002');
  invalid('web/v1/send-message', value);
  value.data.content.forward.mode = 'merged';
  valid('web/v1/send-message', value);
  value.data.content.forward.messageIds.push('5001');
  invalid('web/v1/send-message', value);
});

test('a send quotes up to five distinct messages through exactly one quote field', () => {
  const value = example('web/v1/send-message');
  value.data.content.quoteMessageIds = ['5001', '5002'];
  valid('web/v1/send-message', value);
  value.data.content.quoteMessageId = '5001';
  invalid('web/v1/send-message', value);
  delete value.data.content.quoteMessageId;
  value.data.content.quoteMessageIds = ['5001', '5001'];
  invalid('web/v1/send-message', value);
  value.data.content.quoteMessageIds = ['1', '2', '3', '4', '5', '6'];
  invalid('web/v1/send-message', value);
  value.data.content.quoteMessageIds = ['5001'];
  value.data.content.mentions = [];
  value.data.content.attachmentIds = [];
  value.data.content.forward = { conversationId: '4201', messageIds: ['5001'], mode: 'individual' };
  invalid('web/v1/send-message', value);
  const created = example('web/v1/inbox-event');
  const quote = { messageId: '5001', available: true, seq: '1', senderId: '2', text: 'hello' };
  created.data.message.quotes = [quote, { messageId: '5002', available: false }];
  created.data.message.quote = quote;
  valid('web/v1/inbox-event', created);
});

test('unavailable quotes and recalled messages cannot retain quoted content or reactions', () => {
  const value = example('web/v1/inbox-event');
  const message = value.data.message;
  message.quote = { messageId: '5001', available: false };
  valid('web/v1/inbox-event', value);
  message.quote.text = 'private old body';
  invalid('web/v1/inbox-event', value);
  delete message.quote.text;
  message.status = 'recalled';
  delete message.content;
  delete message.agentTurns;
  invalid('web/v1/inbox-event', value);
  delete message.quote;
  valid('web/v1/inbox-event', value);
});
test('internal warnings expose durable operation status and bounded content', () => {
  const value = example('internal/chat-warning');
  valid('internal/chat-warning', value);
  value.request.text = '';
  invalid('internal/chat-warning', value);
  value.request.text = 'warning';
  value.responses[0].body.data.status = 'sent';
  invalid('internal/chat-warning', value);
});

test('internal relationship events require both versions and a supported envelope version', () => {
  const value = example('internal/user-event');
  valid('internal/user-event', value);
  delete value.data.friendVersion;
  invalid('internal/user-event', value);
  value.data.friendVersion = 0;
  invalid('internal/user-event', value);
  value.data.friendVersion = 1;
  value.schemaVersion = 2;
  invalid('internal/user-event', value);
  value.schemaVersion = 1;
  value.type = 'AgentCreated';
  value.aggregateType = 'agent';
  value.data = { agentId: '1842', ownerId: '901' };
  valid('internal/user-event', value);
  delete value.data.ownerId;
  invalid('internal/user-event', value);
});

test('strict example checks follow relative refs and conditional response data; receivers allow extensions', () => {
  const value = example('http/v1/auth/me');
  value.responses[0].body.data.nicknmae = 'typo';
  invalid('http/v1/auth/me', value);
  valid('http/v1/auth/me', value, { strict: false });
  const nested = example('web/v1/inbox-event');
  nested.data.message.content.typo = true;
  invalid('web/v1/inbox-event', nested);
  valid('web/v1/inbox-event', nested, { strict: false });
});

test('calendar checking applies to timestamp fields, never to user-authored text', () => {
  const value = example('web/v1/send-message');
  value.data.content.text = '2026-02-30 12:00:00';
  valid('web/v1/send-message', value);
  value.data.requestCreatedAt = value.data.content.text;
  invalid('web/v1/send-message', value);
  for (const date of ['2024-02-29 00:00:00', '0099-01-01 00:00:00']) valid('common/timestamp', date);
  for (const date of ['2025-02-29 00:00:00', '2026-04-31 00:00:00', '2026-10-30T08:00:00Z']) invalid('common/timestamp', date);
});

test('serialized frame bytes include JSON escaping and non-BMP characters use code points', () => {
  const value = example('web/v1/send-message');
  value.data.content.text = '😀'.repeat(16000);
  valid('web/v1/send-message', value);
  value.data.content.text += '😀';
  invalid('web/v1/send-message', value);
  const stream = example('agent/v1/turn-event');
  stream.data.text = '\0'.repeat(180000); // Six JSON bytes per control character.
  invalid('agent/v1/turn-event', stream);
  stream.data.text = 'a'.repeat(180000);
  valid('agent/v1/turn-event', stream);
});

test('unread mention lists require a starting sequence and bound their page size', () => {
  const value = example('http/v1/conversations/mentions');
  valid('http/v1/conversations/mentions', value);
  delete value.request.afterSeq;
  invalid('http/v1/conversations/mentions', value);
  value.request.afterSeq = '0';
  value.request.limit = 101;
  invalid('http/v1/conversations/mentions', value);
});

test('reactions accept exactly the enumerated picker emoji', () => {
  const reaction = example('http/v1/conversations/reaction');
  for (const emoji of ['🙂', '🌿', '🚀', '☕', '🥳']) {
    reaction.request.emoji = emoji;
    valid('http/v1/conversations/reaction', reaction);
  }
  for (const emoji of ['🍕', ':+1:', '👍🏽', '']) {
    reaction.request.emoji = emoji;
    invalid('http/v1/conversations/reaction', reaction);
  }
});

test('HTTP endpoints reject null/missing success payloads and incorrectly classified auth failures', () => {
  for (const name of ['agents/onboard', 'connection/ws-tickets', 'conversations/new-context', 'conversations/messages']) {
    const value = example(`http/v1/${name}`);
    value.responses[0].body.data = null;
    invalid(`http/v1/${name}`, value);
  }
  const value = example('http/v1/auth/login');
  value.responses[0].status = 503;
  invalid('http/v1/auth/login', value);
  value.responses[0].status = 200;
  value.responses[0].body.code = 10002;
  invalid('http/v1/auth/login', value);
});

test('onboarding identity and operation queries are fully specified', () => {
  for (const key of ['installId', 'runtime', 'connector']) {
    const value = example('http/v1/agents/onboard');
    delete value.request[key];
    invalid('http/v1/agents/onboard', value);
  }
  const value = example('http/v1/agents/onboarding-operations');
  value.responses[0].body.data.credential = 'dfa_secret';
  invalid('http/v1/agents/onboarding-operations', value, { strict: false });
});

test('Agent runtime is any well-formed identifier rather than a fixed list', () => {
  const onboard = example('http/v1/agents/onboard');
  const list = example('http/v1/agents/list');
  const listed = list.responses[0].body.data[0];
  for (const runtime of ['codebuddy', 'kiro-cli', 'a', `a${'b'.repeat(31)}`]) {
    onboard.request.runtime = runtime;
    valid('http/v1/agents/onboard', onboard);
    listed.runtime = runtime;
    valid('http/v1/agents/list', list);
  }
  for (const runtime of ['', 'CodeBuddy', '1codex', '-codex', 'code_buddy', 'code buddy', `a${'b'.repeat(32)}`, 'codex\n', null]) {
    onboard.request.runtime = runtime;
    invalid('http/v1/agents/onboard', onboard);
    listed.runtime = runtime;
    invalid('http/v1/agents/list', list);
  }
});

test('inbox events carry what their kind needs and never leak recalled text', () => {
  const value = example('web/v1/inbox-synced');
  valid('web/v1/inbox-synced', value);
  for (const [kind, field] of [['read', 'readSeq'], ['messageCreated', 'messageId'], ['turnUpdated', 'turnId']]) {
    const copy = structuredClone(value);
    const event = copy.data.events.find(e => e.kind === kind);
    delete event[field];
    invalid('web/v1/inbox-synced', copy, { strict: false });
  }
  const conversation = example('web/v1/inbox-event');
  conversation.data = { inboxSeq: '44', kind: 'conversationUpdated', conversationId: '4201', conversation: null };
  valid('web/v1/inbox-event', conversation);
  delete conversation.data.conversation;
  invalid('web/v1/inbox-event', conversation);
  const first = example('web/v1/inbox-event');
  first.data.conversation = example('http/v1/conversations/get').responses[0].body.data;
  valid('web/v1/inbox-event', first);
  first.data.conversation = null;
  invalid('web/v1/inbox-event', first, { strict: false });
  const message = example('web/v1/inbox-event');
  message.data.message.status = 'recalled';
  invalid('web/v1/inbox-event', message, { strict: false });
  const page = example('web/v1/inbox-synced');
  page.data.events = Array.from({ length: 201 }, () => page.data.events[0]);
  invalid('web/v1/inbox-synced', page);
});

test('turn states have no queue, deadline or stop-status details', () => {
  const value = example('web/v1/inbox-synced').data.events.find(e => e.kind === 'turnUpdated').turn;
  valid('common/turn-state', value);
  for (const [key, item] of [['phase', 'working'], ['stopStatus', 'requested'], ['resultDeadlineAt', '2026-10-30 08:10:00']]) {
    const copy = structuredClone(value);
    copy[key] = item;
    invalid('common/turn-state', copy);
  }
  for (const state of ['pending', 'dropped']) {
    value.state = state;
    invalid('common/turn-state', value, { strict: false });
  }
});

test('agent turns carry no delivery sequence or per-turn limits and are acknowledged individually', () => {
  const turn = example('agent/v1/turn');
  valid('agent/v1/turn', turn);
  for (const key of ['expiresAt', 'limits', 'stream']) {
    const copy = structuredClone(turn);
    copy.data[key] = key === 'limits' ? {} : key === 'stream' ? true : '2026-10-30 08:03:00';
    invalid('agent/v1/turn', copy);
  }
  const ack = example('agent/v1/ack');
  delete ack.data.turnId;
  invalid('agent/v1/ack', ack, { strict: false });
  const hello = example('agent/v1/hello');
  delete hello.data.activeTurns;
  invalid('agent/v1/hello', hello, { strict: false });
  const ping = example('agent/v1/ping');
  ping.data.activeTurns = [{ conversationId: '4201' }];
  invalid('agent/v1/ping', ping, { strict: false });
});

test('receivers reject a retired kind next to its replacement but keep accepting unknown fields', () => {
  const cases = [
    ['agent/v1/hello', v => v.data.runtime, 'codex'],
    ['agent/v1/runtime-status', v => v.data, 'codex'],
    ['agent/v1/turn', v => v.data.conversation, 'direct'],
    ['agent/v1/turn-event', v => v.data, 'text'],
    ['web/v1/turn-stream', v => v.data, 'reply'],
  ];
  for (const [name, target, kind] of cases) {
    const extended = example(name);
    target(extended).futureField = true;
    valid(name, extended, { strict: false });
    const mixed = example(name);
    target(mixed).kind = kind;
    invalid(name, mixed, { strict: false });
  }
});

test('agent results have four outcomes and only replied carries a reply', () => {
  const value = example('agent/v1/turn-result');
  for (const outcome of ['noReply', 'cancelled']) {
    const copy = structuredClone(value);
    copy.data.outcome = outcome;
    invalid('agent/v1/turn-result', copy, { strict: false });
    delete copy.data.reply;
    valid('agent/v1/turn-result', copy);
  }
  const failed = structuredClone(value);
  failed.data.outcome = 'failed';
  delete failed.data.reply;
  invalid('agent/v1/turn-result', failed, { strict: false });
  failed.data.error = { code: 50005, message: 'idle timeout' };
  valid('agent/v1/turn-result', failed);
});

test('a long-reply upload names its turn', () => {
  const value = example('http/v1/attachments/create');
  valid('http/v1/attachments/create', value);
  delete value.request.turnId;
  invalid('http/v1/attachments/create', value, { strict: false });
});

test('full-text reply allows one extra attachment while human and skill input cannot use that slot', () => {
  const { value } = readJson(path.join(root, 'tests/valid/reply-full-text-extra-slot.json'));
  valid('web/v1/inbox-event', value);
  value.data.message.content.attachments[0].purpose = 'replyFullText';
  invalid('web/v1/inbox-event', value);
  value.data.message.content.attachments.forEach(a => { a.purpose = 'normal'; });
  invalid('web/v1/inbox-event', value);
  const send = example('web/v1/send-message');
  send.data.content.attachmentIds = ['1','2','3','4','5','6'];
  invalid('web/v1/send-message', send);
});

test('replied cannot be empty or carry a failure; temporary auth outage does not expire login', () => {
  const value = example('agent/v1/turn-result');
  value.data.reply = { format: 'markdown', text: '', attachmentIds: [] };
  invalid('agent/v1/turn-result', value);
  value.data.reply.text = 'hello';
  value.data.error = { code: 10008, message: 'unavailable' };
  invalid('agent/v1/turn-result', value);
  invalid('web/v1/auth-expired', { type: 'authExpired', data: { reason: 'authenticationUnavailable' } });
  valid('web/v1/error', { type: 'error', data: { code: 10002, message: 'temporarily unavailable' } });
});

test('thinking is bounded in UTF-8 bytes independently of whole-frame size', () => {
  const value = example('agent/v1/turn-result');
  value.data.thinking = { text: '中'.repeat(21845), truncated: false, originalBytes: 65535 };
  valid('agent/v1/turn-result', value);
  value.data.thinking.text += '中';
  invalid('agent/v1/turn-result', value);
});

test('common definitions reject invalid IDs, envelopes, pagination and unknown error numbers', () => {
  invalid('common/id', 123);
  invalid('common/error-code', 99999);
  invalid('common/error', { code: 200, message: 'not an error' });
  invalid('common/response', { code: 200, message: 'ok', traceId: 'trace' });
  invalid('common/page', { items: [] });
  invalid('common/envelope', { data: {} });
  invalid('common/client-request-id', 'a'.repeat(65));
});

// Each channel/HTTP schema must reject an invalid frame, not just compile.
for (const file of jsonFiles(path.join(root, 'examples')).filter(f => !f.includes('/flow/'))) {
  const name = path.relative(path.join(root, 'examples'), file).replace(/\.json$/, '');
  if (!/^(web|agent|http)\//.test(name)) continue;
  test(`${name}: rejects a missing required envelope field`, () => {
    const value = readJson(file);
    const schema = validators.wire.getSchema(`${name}.schema.json`).schema;
    delete value[schema.required[0]];
    invalid(name, value, { strict: false });
  });
}

test('inbox sync requests are bounded', () => {
  const request = example('web/v1/sync-inbox');
  valid('web/v1/sync-inbox', request);
  request.data.limit = 201;
  invalid('web/v1/sync-inbox', request);
  const read = example('web/v1/mark-read');
  delete read.id;
  invalid('web/v1/mark-read', read);
});

test('a friend request may carry the other user as a profile, and the profile is checked', () => {
  for (const name of ['http/v1/friend-requests/list', 'http/v1/agents/friend-requests-list']) {
    const value = example(name);
    valid(name, value);
    delete value.responses[0].body.data.items[0].peer;
    valid(name, value);
    value.responses[0].body.data.items[0].peer = { id: '901', type: 'agent', nickname: 'Bot', language: 'en' };
    invalid(name, value);
  }
  for (const name of ['http/v1/friend-requests/get', 'http/v1/agents/friend-requests-get']) {
    const value = example(name);
    valid(name, value);
    value.responses[0].body.data.peer.nickname = '';
    invalid(name, value);
  }
});
