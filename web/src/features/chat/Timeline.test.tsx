import { beforeEach, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { testProviders } from '../../test/providers';
import { setLanguage } from '../../shared/i18n';
import { emptyConversation, putMessage } from './model';
import { Timeline } from './Timeline';
import type { Message } from '../../shared/protocol/common';
import type { WebTurnStream } from '../../shared/protocol/web';

beforeEach(async () => {
  await setLanguage('en');
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  );
});

function scrollBox(element: HTMLElement, height: number) {
  Object.defineProperty(element, 'scrollHeight', { configurable: true, value: height });
  Object.defineProperty(element, 'clientHeight', { configurable: true, value: 500 });
}

const message = (id: string, seq: string, text: string): Message => ({
  id,
  conversationId: '4',
  seq,
  kind: 'user',
  status: 'normal',
  sender: { id: '2', type: 'human' },
  sentAt: '2026-11-04 10:00:00',
  messageVersion: 1,
  content: { format: 'markdown', text, mentions: [], attachments: [] },
});

it('a streaming fragment appends text without copying the messages or resorting the timeline', () => {
  const { runtime, Wrapper } = testProviders();
  const room = { ...emptyConversation(), loading: false };
  putMessage(room, message('10', '10', 'earlier'));
  putMessage(room, message('12', '12', 'later'));
  // The reply itself has not arrived yet; only its stream is running.
  runtime.chat.store.setState({ rooms: { '4': room } });
  // Spy on the sort the timeline applies to its message list.
  const sort = vi.spyOn(Array.prototype, 'sort');
  render(<Timeline id="4" members={[]} />, { wrapper: Wrapper });
  expect(screen.queryByRole('status')).toBeNull();
  const sortsBefore = sort.mock.calls.length;
  const messagesBefore = runtime.chat.store.getState().rooms['4'].messages;
  const revisionBefore = runtime.chat.store.getState().rooms['4'].revision;
  const streamRevisionBefore = runtime.chat.store.getState().rooms['4'].streamRevision;
  const stream = (text: string, streamSeq: string): WebTurnStream => ({
    type: 'turnStream',
    id: '',
    data: {
      conversationId: '4',
      turnId: '20',
      agentId: '3',
      triggerMessageId: '14',
      streamType: 'reply',
      operation: 'append',
      streamSeq,
      text,
    },
  });
  runtime.chat.frame(stream('Hel', '1'), 16000);
  runtime.chat.frame(stream('lo', '2'), 16000);
  const after = runtime.chat.store.getState().rooms['4'];
  expect(after.messages).toBe(messagesBefore);
  expect(after.revision).toBe(revisionBefore);
  expect(after.streamRevision).toBe(streamRevisionBefore + 2);
  expect(after.streams['20'].reply?.text).toBe('Hello');
  // The sorted message list was not recomputed for the two fragments.
  expect(sort.mock.calls.length).toBe(sortsBefore);
});

it('keeps following the newest message when layout, not the reader, moves the scroll position', () => {
  const { runtime, Wrapper } = testProviders();
  runtime.chat.store.setState({ rooms: { '4': { ...emptyConversation(), loading: false } } });
  const view = render(<Timeline id="4" members={[]} />, { wrapper: Wrapper });
  const timeline = view.container.querySelector<HTMLElement>('.timeline')!;
  scrollBox(timeline, 4000);
  // A row measuring smaller (or the composer growing) clamps the position 300px from the end.
  timeline.scrollTop = 3200;
  fireEvent.scroll(timeline);
  expect(timeline.scrollTop).toBe(4000);
  // A real wheel gesture leaves the newest message and is respected.
  fireEvent.wheel(timeline);
  timeline.scrollTop = 1200;
  fireEvent.scroll(timeline);
  expect(timeline.scrollTop).toBe(1200);
});

it('offers jumps to unread mentions in order and to the first unread message', async () => {
  const { runtime, Wrapper } = testProviders();
  runtime.chat.store.setState({
    rooms: { '4': { ...emptyConversation(), loading: false } },
    conversations: {
      items: [
        {
          id: '4',
          kind: 'group',
          name: 'Team',
          lastSeq: '40',
          readSeq: '10',
          unread: 30,
          hasUnreadMention: true,
          lastMessage: null,
        },
      ],
      nextCursor: null,
    },
  });
  const request = vi.spyOn(runtime.api, 'request').mockResolvedValue({
    items: [
      { messageId: '12', seq: '12' },
      { messageId: '25', seq: '25' },
    ],
    hasMore: false,
  });
  const locate = vi.spyOn(runtime.chat, 'locate').mockResolvedValue(true);
  const locateSeq = vi.spyOn(runtime.chat, 'locateSeq').mockResolvedValue(true);
  render(<Timeline id="4" group members={[]} />, { wrapper: Wrapper });
  const mentions = await screen.findByRole('button', { name: '2 mentions' });
  expect(request).toHaveBeenCalledWith('/api/v1/conversations/4/mentions?afterSeq=10&limit=100');
  fireEvent.click(mentions);
  expect(locate).toHaveBeenCalledWith('4', '12', '12');
  fireEvent.click(screen.getByRole('button', { name: 'Mentioned you' }));
  expect(locate).toHaveBeenLastCalledWith('4', '25', '25');
  expect(screen.queryByRole('button', { name: /Mentioned you|mentions/ })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: '30 unread messages' }));
  expect(locateSeq).toHaveBeenCalledWith('4', '11');
  expect(screen.queryByRole('button', { name: '30 unread messages' })).toBeNull();
});
