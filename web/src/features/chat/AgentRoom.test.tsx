import { beforeEach, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { testProviders } from '../../test/providers';
import { setLanguage } from '../../shared/i18n';
import { AgentRoom } from './AgentRoom';
import type { ConversationsMessagesData } from '../../shared/protocol/http';
import type { Message } from '../../shared/protocol/common';

const message = (id: string, text: string): Message => ({
  id,
  seq: id,
  conversationId: '4',
  kind: 'user',
  status: 'normal',
  sender: { id: '3', type: 'agent' },
  messageVersion: 1,
  sentAt: '2026-11-09 01:00:00',
  content: { format: 'markdown', text, mentions: [], attachments: [] },
});
const page = (items: Message[], more = false): ConversationsMessagesData => ({
  items,
  hasMore: more,
  nextCursor: more ? '10' : null,
  range: { fromSeq: '1', toSeq: '20' },
  visibleFromSeq: '0',
  expiredBeforeSeq: null,
});

beforeEach(async () => {
  await setLanguage('en');
  HTMLElement.prototype.scrollIntoView = vi.fn();
});
it('appends older Agent history chronologically without sending reads or showing a composer', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = testProviders();
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    if (path.includes('/friends?')) return { items: [], nextCursor: null };
    if (path.includes('/messages'))
      return path.includes('beforeSeq=10')
        ? page([message('5', 'Older message')])
        : page([message('20', 'Newest message')], true);
    if (path.includes('/members')) return { items: [] };
    return { id: '4', kind: 'direct', peer: { id: '1', nickname: 'Owner' } };
  });
  render(<AgentRoom id="4" agentId="3" />, { wrapper: Wrapper });
  expect(await screen.findByText('Newest message')).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Load earlier messages' }));
  expect(await screen.findByText('Older message')).toBeVisible();
  expect(screen.getByText('Newest message')).toBeVisible();
  const texts = screen.getAllByRole('article').map((node) => node.textContent);
  expect(texts[0]).toContain('Older message');
  expect(texts[1]).toContain('Newest message');
  expect(screen.queryByRole('textbox', { name: 'Message' })).toBeNull();
  expect(
    request.mock.calls.every(
      ([path]) =>
        (path.includes('asAgent=3') || path.startsWith('/api/v1/agents/3/')) &&
        !path.includes('/read'),
    ),
  ).toBe(true);
});
it('searches and locates using Agent authorization then returns to the latest history', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = testProviders();
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    if (path.includes('/friends?')) return { items: [], nextCursor: null };
    if (path.includes('/messages/search'))
      return { items: [message('5', 'Locate me')], nextCursor: null };
    if (path.includes('/messages'))
      return path.includes('beforeSeq=6')
        ? page([message('5', 'Locate me')])
        : page([message('20', 'Latest')]);
    if (path.includes('/members')) return { items: [] };
    return { id: '4', kind: 'direct', peer: { id: '1', nickname: 'Owner' } };
  });
  render(<AgentRoom id="4" agentId="3" />, { wrapper: Wrapper });
  await screen.findByText('Latest');
  await user.click(screen.getByRole('button', { name: 'Conversation details' }));
  await user.click(screen.getByRole('button', { name: 'Search messages' }));
  await user.type(screen.getByRole('textbox', { name: 'Search messages' }), 'Locate');
  await user.click(screen.getByRole('button', { name: 'Search' }));
  await user.click(await screen.findByRole('button', { name: /Locate me/ }));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(screen.getByText('Locate me').closest('.located-message')).not.toBeNull();
  expect(
    request.mock.calls.some(([path]) => path.includes('beforeSeq=6') && path.includes('asAgent=3')),
  ).toBe(true);
  await user.click(screen.getByRole('button', { name: /Back to latest/ }));
  expect(await screen.findByText('Latest')).toBeVisible();
});

it('refreshes the Agent answers every ten seconds and immediately on demand', async () => {
  vi.useFakeTimers();
  const { runtime, Wrapper } = testProviders();
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    if (path.includes('/friends?')) return { items: [], nextCursor: null };
    if (path.includes('/messages'))
      return path.includes('beforeSeq=10')
        ? page([message('5', 'Older message')])
        : page([message('20', 'Newest message')]);
    if (path.includes('/members')) return { items: [] };
    return { id: '4', kind: 'direct', peer: { id: '1', nickname: 'Owner' } };
  });
  const answers = () => request.mock.calls.filter(([path]) => path.includes('/conversations/4?'));
  render(<AgentRoom id="4" agentId="3" />, { wrapper: Wrapper });
  await act(async () => {
    await vi.advanceTimersByTimeAsync(0);
  });
  expect(screen.getByText('Newest message')).toBeVisible();
  const initial = answers().length;
  await act(async () => {
    await vi.advanceTimersByTimeAsync(10000);
  });
  expect(answers().length).toBeGreaterThan(initial);
  // The button pulls the room's answers without waiting for the timer.
  fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
  await act(async () => {
    await vi.advanceTimersByTimeAsync(0);
  });
  expect(answers().length).toBeGreaterThan(initial + 1);
  expect(screen.getByText('Newest message')).toBeVisible();
});
