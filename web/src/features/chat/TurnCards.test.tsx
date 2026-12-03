import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { testProviders } from '../../test/providers';
import { alice, withFriends } from '../../test/fixtures';
import { setLanguage } from '../../shared/i18n';
import { emptyConversation, putTurn } from './model';
import { TurnCards } from './TurnCards';
import type { Turn } from '../../shared/protocol/common';
const turn: Turn = {
  conversationId: '4',
  turnId: '9',
  agentId: '3',
  triggerMessageId: '10',
  state: 'processing',
  stateVersion: 1,
};
beforeEach(async () => {
  await setLanguage('en');
});
it('shows live state and Stop in the bubble header for the trigger sender and disables Stop while offline', () => {
  const { runtime, Wrapper } = testProviders();
  const room = emptyConversation();
  room.messages['10'] = {
    id: '10',
    seq: '2',
    conversationId: '4',
    kind: 'user',
    status: 'normal',
    sender: { id: alice.id, type: 'human' },
    sentAt: '2026-11-09 00:00:00',
    messageVersion: 1,
  };
  room.turns['9'] = turn;
  room.streams['9'] = { reply: { text: 'Visible answer', seq: '1', gap: false } };
  runtime.chat.store.setState({ rooms: { '4': room } });
  runtime.ui.setState({ connection: { status: 'stopped', showReconnecting: false } });
  render(<TurnCards id="4" triggerId="10" members={[]} />, { wrapper: Wrapper });
  const stop = screen.getByRole('button', { name: 'Stop' });
  expect(stop).toBeDisabled();
  expect(stop.closest('.thinking-panel')).not.toBeNull();
  expect(stop.closest('.bubble')).toHaveClass('agent-reply');
  expect(screen.getByText('Visible answer').closest('.bubble')).toHaveClass('agent-reply');
  expect(screen.getByText('Processing').closest('.thinking-panel')).not.toBeNull();
});
it('keeps the thinking toggle and Stop as separate controls in the bubble header', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = testProviders();
  const cancel = vi.spyOn(runtime.chat, 'cancel').mockImplementation(() => {});
  const room = ownTrigger();
  room.turns['9'] = turn;
  room.streams['9'] = { thinking: { text: 'Checking the request', seq: '1', gap: false } };
  runtime.chat.store.setState({ rooms: { '4': room } });
  runtime.ui.setState({ connection: { status: 'ready', showReconnecting: false } });
  vi.spyOn(runtime.api, 'request').mockImplementation(
    withFriends(async () => ({ items: [{ userId: '3', online: true }] })),
  );
  render(<TurnCards id="4" triggerId="10" members={[agent]} />, { wrapper: Wrapper });
  const toggle = screen.getByRole('button', { name: /^Thinking…/ });
  const stop = screen.getByRole('button', { name: 'Stop' });
  expect(toggle.contains(stop)).toBe(false);
  expect(stop.contains(toggle)).toBe(false);

  await user.click(toggle);
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  expect(cancel).not.toHaveBeenCalled();

  await user.click(stop);
  expect(cancel).toHaveBeenCalledWith('4', '9');
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
});
it('retains generated reply after cancellation and hides it from other senders', () => {
  const { runtime, Wrapper } = testProviders();
  const room = emptyConversation();
  room.streams['9'] = { reply: { text: 'Partial answer', seq: '1', gap: false } };
  putTurn(room, { ...turn, state: 'cancelled', stateVersion: 2 });
  expect(room.streams['9'].reply?.text).toBe('Partial answer');
  room.messages['10'] = {
    id: '10',
    seq: '2',
    conversationId: '4',
    kind: 'user',
    status: 'normal',
    sender: { id: 'other', type: 'human' },
    sentAt: '2026-11-09 00:00:00',
    messageVersion: 1,
  };
  runtime.chat.store.setState({ rooms: { '4': room } });
  vi.spyOn(runtime.api, 'request').mockResolvedValue(null);
  render(<TurnCards id="4" triggerId="10" members={[]} />, { wrapper: Wrapper });
  expect(screen.queryByText('Partial answer')).toBeNull();
  expect(screen.queryByRole('button', { name: 'Stop' })).toBeNull();
  expect(
    screen.getByText('Stopped. The Agent did not finish this reply.').closest('.bubble'),
  ).not.toBeNull();
});
const agent = {
  id: '3',
  type: 'agent' as const,
  nickname: 'Nova',
  language: 'en' as const,
  owner: { id: alice.id, nickname: 'Alice' },
};
function ownTrigger() {
  const room = emptyConversation();
  room.messages['10'] = {
    id: '10',
    seq: '2',
    conversationId: '4',
    kind: 'user',
    status: 'normal',
    sender: { id: alice.id, type: 'human' },
    sentAt: '2026-11-09 00:00:00',
    messageVersion: 1,
  };
  return room;
}
it('keeps thinking open at the top of the bubble until the reply starts, then folds it', async () => {
  const { runtime, Wrapper } = testProviders();
  const room = ownTrigger();
  room.turns['9'] = turn;
  room.streams['9'] = { thinking: { text: 'Checking the request', seq: '1', gap: false } };
  runtime.chat.store.setState({ rooms: { '4': room } });
  const view = render(<TurnCards id="4" triggerId="10" members={[agent]} />, { wrapper: Wrapper });
  const toggle = screen.getByRole('button', { name: /^Thinking…/ });
  expect(toggle).toHaveAttribute('aria-expanded', 'true');
  expect(screen.getByText('Checking the request')).toBeVisible();
  const replied = ownTrigger();
  replied.turns['9'] = turn;
  replied.streams['9'] = {
    thinking: { text: 'Checking the request', seq: '1', gap: false },
    reply: { text: 'Here is the answer', seq: '1', gap: false },
  };
  runtime.chat.store.setState({ rooms: { '4': replied } });
  view.rerender(<TurnCards id="4" triggerId="10" members={[agent]} />);
  const folded = await screen.findByRole('button', { name: /^Thinking(?!…)/ });
  expect(folded).toHaveAttribute('aria-expanded', 'false');
  expect(screen.queryByText('Checking the request')).toBeNull();
  const bubble = screen.getByText('Here is the answer').closest('.bubble');
  expect(bubble?.firstElementChild).toHaveClass('thinking-panel');
});
it('streams the thinking to the trigger sender even when they do not own the Agent', () => {
  const { runtime, Wrapper } = testProviders();
  const room = ownTrigger();
  room.turns['9'] = turn;
  room.streams['9'] = { thinking: { text: 'Checking the request', seq: '1', gap: false } };
  runtime.chat.store.setState({ rooms: { '4': room } });
  const agentOfSomeoneElse = { ...agent, owner: { id: '999', nickname: 'Other' } };
  render(<TurnCards id="4" triggerId="10" members={[agentOfSomeoneElse]} />, {
    wrapper: Wrapper,
  });
  expect(screen.getByRole('button', { name: /^Thinking…/ })).toBeVisible();
  expect(screen.getByText('Checking the request')).toBeVisible();
});
it('shows the offline hint only while a turn is still waiting or running', () => {
  const { runtime, Wrapper } = testProviders();
  const room = ownTrigger();
  room.turns['9'] = { ...turn, state: 'failed', stateVersion: 2 };
  runtime.chat.store.setState({ rooms: { '4': room } });
  render(<TurnCards id="4" triggerId="10" members={[agent]} />, { wrapper: Wrapper });
  expect(screen.queryByText(/Agent is offline/)).toBeNull();
});
it('shows the offline hint for a running turn when presence reports the Agent offline', async () => {
  const { runtime, Wrapper } = testProviders();
  const room = ownTrigger();
  room.turns['9'] = turn;
  runtime.chat.store.setState({ rooms: { '4': room } });
  runtime.ui.setState({ connection: { status: 'ready', showReconnecting: false } });
  const request = vi
    .spyOn(runtime.api, 'request')
    .mockImplementation(withFriends(async () => ({ items: [{ userId: '3', online: false }] })));
  render(<TurnCards id="4" triggerId="10" members={[agent]} />, { wrapper: Wrapper });
  expect(await screen.findByText('Agent is offline; the task may still be running')).toBeVisible();
  expect(request).toHaveBeenCalledWith('/api/v1/presence/query', {
    method: 'POST',
    body: { userIds: ['3'] },
  });
});
it('treats a failed turn that published its error text as answered and keeps other outcomes in bubbles', () => {
  const { runtime, Wrapper } = testProviders();
  const room = ownTrigger();
  room.turns['9'] = { ...turn, state: 'failed', stateVersion: 2 };
  room.turns['8'] = { ...turn, turnId: '8', agentId: '5', state: 'failed', stateVersion: 2 };
  room.turns['7'] = { ...turn, turnId: '7', agentId: '6', state: 'undelivered', stateVersion: 2 };
  room.messages['11'] = {
    id: '11',
    seq: '3',
    conversationId: '4',
    kind: 'user',
    status: 'normal',
    sender: { id: '3', type: 'agent' },
    content: { format: 'markdown', text: 'usage limit reached', mentions: [], attachments: [] },
    turn: { id: '9', triggerMessageId: '10' },
    sentAt: '2026-11-09 00:00:01',
    messageVersion: 1,
  };
  runtime.chat.store.setState({ rooms: { '4': room } });
  vi.spyOn(runtime.api, 'request').mockResolvedValue(null);
  const view = render(<TurnCards id="4" triggerId="10" members={[agent]} />, { wrapper: Wrapper });
  expect(
    screen.getByText('The Agent could not finish this reply.').closest('.bubble'),
  ).not.toBeNull();
  expect(
    screen.getByText('Not delivered: the Agent was offline.').closest('.bubble'),
  ).not.toBeNull();
  expect(view.container.querySelector('[data-turn="9"]')).toBeNull();
});
it('shows the time spent in the header while the Agent works', () => {
  vi.useFakeTimers({ now: new Date('2026-11-09T00:00:12Z') });
  try {
    const { runtime, Wrapper } = testProviders();
    const room = ownTrigger();
    room.turns['9'] = turn;
    runtime.chat.store.setState({ rooms: { '4': room } });
    vi.spyOn(runtime.api, 'request').mockResolvedValue(null);
    render(<TurnCards id="4" triggerId="10" members={[agent]} />, { wrapper: Wrapper });
    expect(screen.getByText('12s')).toBeVisible();
  } finally {
    vi.useRealTimers();
  }
});
