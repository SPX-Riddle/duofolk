import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { testProviders } from '../../test/providers';
import { alice, bob, withFriends } from '../../test/fixtures';
import { setLanguage } from '../../shared/i18n';
import { MessageView } from './MessageView';
import type { Message, Profile } from '../../shared/protocol/common';
const reply = (hasThinking?: boolean): Message => ({
  id: '11',
  seq: '3',
  conversationId: '4',
  kind: 'user',
  status: 'normal',
  sender: { id: '3', type: 'agent' },
  sentAt: '2026-11-09 00:00:00',
  messageVersion: 1,
  turn: { id: '9', triggerMessageId: '10', ...(hasThinking ? { hasThinking } : {}) },
  content: { format: 'markdown', text: 'Final answer', mentions: [], attachments: [] },
});
const agentOf = (owner: Profile): Profile => ({
  id: '3',
  type: 'agent',
  nickname: 'Nova',
  language: 'en',
  owner: { id: owner.id, nickname: owner.nickname },
});
beforeEach(async () => {
  await setLanguage('en');
});
it('puts retained thinking folded above the reply and loads it on expansion', async () => {
  const { runtime, Wrapper } = testProviders();
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(
    withFriends(async () => ({
      text: 'Reasoned steps',
      truncated: false,
      originalBytes: 14,
      model: 'm',
    })),
  );
  render(<MessageView message={reply(true)} members={[agentOf(alice)]} />, { wrapper: Wrapper });
  const toggle = screen.getByRole('button', { name: 'Thinking' });
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  expect(screen.getByText('Final answer').closest('.bubble')?.firstElementChild).toHaveClass(
    'thinking-panel',
  );
  await userEvent.click(toggle);
  expect(await screen.findByText('Reasoned steps')).toBeVisible();
  expect(request).toHaveBeenCalledWith(
    '/api/v1/conversations/4/agent-turns/9/thinking',
    expect.anything(),
  );
});
it('shows no thinking entry when none was recorded', () => {
  const { Wrapper } = testProviders();
  render(<MessageView message={reply()} members={[agentOf(alice)]} />, { wrapper: Wrapper });
  expect(screen.queryByRole('button', { name: 'Thinking' })).toBeNull();
  expect(screen.getByText('Completed')).toBeVisible();
});
it('shows the total time from the trigger message to the reply', () => {
  const { Wrapper } = testProviders();
  render(
    <MessageView
      message={reply(true)}
      members={[agentOf(alice)]}
      startedAt="2026-11-08 23:58:55"
    />,
    { wrapper: Wrapper },
  );
  expect(screen.getByRole('button', { name: /^Thinking/ })).toHaveTextContent('1m 5s');
});
it('offers the retained thinking to a viewer who is not the Agent owner', async () => {
  const { runtime, Wrapper } = testProviders();
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(
    withFriends(async () => ({
      text: 'Reasoned steps',
      truncated: false,
      originalBytes: 14,
      model: 'm',
    })),
  );
  render(<MessageView message={reply(true)} members={[agentOf(bob)]} />, { wrapper: Wrapper });
  const toggle = screen.getByRole('button', { name: 'Thinking' });
  await userEvent.click(toggle);
  expect(await screen.findByText('Reasoned steps')).toBeVisible();
  expect(request).toHaveBeenCalledWith(
    '/api/v1/conversations/4/agent-turns/9/thinking',
    expect.anything(),
  );
});
it('names the sender by remark but keeps the nickname inside mentions', async () => {
  const { runtime, Wrapper } = testProviders();
  vi.spyOn(runtime.api, 'request').mockResolvedValue({
    items: [
      { user: agentOf(alice), remark: 'Helper' },
      { user: bob, remark: 'Buddy' },
    ],
    nextCursor: null,
  });
  const message = reply();
  message.content = { format: 'markdown', text: '@Bob hi', mentions: [bob.id], attachments: [] };
  render(<MessageView message={message} members={[agentOf(alice), bob]} />, { wrapper: Wrapper });
  expect(await screen.findByText('Helper')).toBeVisible();
  expect(screen.getByText('@Bob', { selector: '.mention' })).toBeVisible();
  expect(screen.queryByText(/Buddy/)).toBeNull();
});
