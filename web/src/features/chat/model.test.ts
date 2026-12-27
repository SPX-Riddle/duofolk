import { describe, expect, it } from 'vitest';
import {
  advanceThrough,
  conversationName,
  copyState,
  emptyConversation,
  mergeStream,
  putMessage,
  putTurn,
  removeMessage,
  terminal,
} from './model';
import type { Message, Turn } from '../../shared/protocol/common';
const message = (version = 1): Message => ({
  id: '10',
  conversationId: '1',
  seq: '12',
  kind: 'user',
  status: 'normal',
  sentAt: '2026-11-04 10:00:00',
  messageVersion: version,
  content: { format: 'markdown', text: 'private', mentions: [], attachments: [] },
  sender: { id: '2', type: 'human' },
});
const turn = (state: Turn['state'] = 'processing', version = 1): Turn => ({
  conversationId: '1',
  turnId: '20',
  agentId: '3',
  triggerMessageId: '10',
  state,
  stateVersion: version,
});
describe('versioned message merging', () => {
  it('never lets an older version overwrite a newer one or revive a recall', () => {
    const s = emptyConversation();
    putMessage(s, message());
    putMessage(s, message(0));
    expect(s.messages['10'].messageVersion).toBe(1);
    // A recall event carries no content of its own.
    const recalled: Message = { ...message(2), status: 'recalled' };
    delete recalled.content;
    putMessage(s, recalled);
    expect(s.messages['10'].status).toBe('recalled');
    expect(s.messages['10'].content).toBeUndefined();
    putMessage(s, message(1));
    expect(s.messages['10'].status).toBe('recalled');
  });
  it('merges turn state carried by a message and keeps it when the field is absent', () => {
    const s = emptyConversation();
    putMessage(s, { ...message(), agentTurns: [turn('queued', 1)] });
    expect(s.turns['20'].state).toBe('queued');
    // Delivery views shared across receivers omit agentTurns; they must not clear the state.
    putMessage(s, message(2));
    expect(s.turns['20'].state).toBe('queued');
    putMessage(s, { ...message(3), agentTurns: [turn('processing', 2)] });
    expect(s.turns['20'].state).toBe('processing');
  });
  it('never advances the loaded watermark from a repeated or older seq', () => {
    const s = emptyConversation();
    advanceThrough(s, '11');
    expect(s.through).toBe('11');
    advanceThrough(s, '11');
    advanceThrough(s, '10');
    expect(s.through).toBe('11');
  });
  it('does not bring a message back after the viewer deleted it for themselves', () => {
    const s = emptyConversation();
    putMessage(s, message());
    removeMessage(s, '10');
    expect(s.messages['10']).toBeUndefined();
    putMessage(s, message(4));
    expect(s.messages['10']).toBeUndefined();
  });
  it('merges state versions without reviving terminal turns', () => {
    const s = emptyConversation();
    putTurn(s, turn('cancelled', 4));
    putTurn(s, turn('processing', 3));
    putTurn(s, turn('queued', 5));
    expect(s.turns['20'].state).toBe('cancelled');
    expect(terminal(s.turns['20'])).toBe(true);
  });
  it('keeps reply and thinking sequence spaces independent and supports replace and reset', () => {
    const s = emptyConversation();
    putTurn(s, turn());
    const base = {
      conversationId: '1',
      turnId: '20',
      agentId: '3',
      triggerMessageId: '10',
      operation: 'append' as const,
      streamSeq: '1',
      text: 'A',
    };
    mergeStream(s, { ...base, streamType: 'reply' }, 100);
    mergeStream(s, { ...base, streamType: 'thinking', text: 'secret' }, 100);
    mergeStream(s, { ...base, streamType: 'reply', streamSeq: '3', text: 'C' }, 100);
    expect(s.streams['20'].reply).toMatchObject({ text: 'AC', gap: true });
    mergeStream(
      s,
      { ...base, streamType: 'reply', streamSeq: '4', operation: 'replace', text: 'ABC' },
      100,
    );
    expect(s.streams['20'].reply).toMatchObject({ text: 'ABC', gap: false });
    mergeStream(s, { ...base, streamType: 'reply', streamSeq: '5', reset: true, text: 'new' }, 100);
    expect(s.streams['20'].reply).toMatchObject({ text: 'new', gap: false });
    expect(s.streams['20'].thinking?.text).toBe('secret');
  });
  it('ignores duplicate and late streams after formal result or terminal state', () => {
    const s = emptyConversation();
    putTurn(s, turn('replied', 2));
    mergeStream(
      s,
      {
        conversationId: '1',
        turnId: '20',
        agentId: '3',
        triggerMessageId: '10',
        streamType: 'reply',
        operation: 'append',
        streamSeq: '999',
        text: 'late',
      },
      100,
    );
    expect(s.streams['20']).toBeUndefined();
  });
  it('does not mix multiple Agents or count UTF-16 units as codepoints', () => {
    const s = emptyConversation();
    for (const id of ['20', '21'])
      mergeStream(
        s,
        {
          conversationId: '1',
          turnId: id,
          agentId: id,
          triggerMessageId: '10',
          streamType: 'reply',
          operation: 'replace',
          streamSeq: '1',
          text: '😀abc',
        },
        2,
      );
    expect(s.streams['20'].reply?.text).toBe('😀a');
    expect(s.streams['21'].reply?.text).toBe('😀a');
  });
  it('bumps the stream revision only, never the message revision, so the timeline does not resort', () => {
    const s = emptyConversation();
    putMessage(s, message());
    const afterMessage = s.revision;
    const streamRevision = s.streamRevision;
    mergeStream(
      s,
      {
        conversationId: '1',
        turnId: '20',
        agentId: '3',
        triggerMessageId: '10',
        streamType: 'reply',
        operation: 'append',
        streamSeq: '1',
        text: 'a',
      },
      100,
    );
    expect(s.revision).toBe(afterMessage);
    expect(s.streamRevision).toBe(streamRevision + 1);
    putMessage(s, { ...message(2), id: '11', seq: '13' });
    expect(s.revision).toBe(afterMessage + 1);
  });
  it('copies only the streams for a fragment, leaving the messages shared', () => {
    const s = emptyConversation();
    putMessage(s, message());
    putTurn(s, turn());
    mergeStream(
      s,
      {
        conversationId: '1',
        turnId: '20',
        agentId: '3',
        triggerMessageId: '10',
        streamType: 'reply',
        operation: 'append',
        streamSeq: '1',
        text: 'a',
      },
      100,
    );
    const streams = copyState(s, 'streams');
    expect(streams.messages).toBe(s.messages);
    expect(streams.turns).toBe(s.turns);
    expect(streams.removed).toBe(s.removed);
    expect(streams.streams).not.toBe(s.streams);
    expect(streams.streams['20']).not.toBe(s.streams['20']);
    const all = copyState(s);
    expect(all.messages).not.toBe(s.messages);
    expect(all.streams).not.toBe(s.streams);
  });
});

it('uses the nickname when a friend has no remark', () => {
  expect(conversationName({ peer: { nickname: 'Friend', remark: '' } }, 'System')).toBe('Friend');
  expect(conversationName({ peer: { nickname: 'Friend', remark: 'My friend' } }, 'System')).toBe(
    'My friend',
  );
});
