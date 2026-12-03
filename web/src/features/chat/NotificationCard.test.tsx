import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { testProviders } from '../../test/providers';
import { alice, bob } from '../../test/fixtures';
import { setLanguage } from '../../shared/i18n';
import type { Message } from '../../shared/protocol/common';
import { NotificationCard } from './NotificationCard';

beforeEach(async () => {
  await setLanguage('en');
});
const notice = (type: string) =>
  ({
    id: '9',
    conversationId: '4',
    seq: '1',
    kind: 'system',
    sender: null,
    status: 'normal',
    sentAt: '2026-11-10 02:00:00',
    messageVersion: 1,
    content: { type, params: { requestId: '60' } },
  }) as unknown as Message;

it('lets the receiver answer a pending request inside the card and then shows the outcome', async () => {
  const { runtime, Wrapper } = testProviders();
  let status = 'pending';
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path, options) => {
    if (path.includes('/friends?')) return { items: [], nextCursor: null };
    if (path === '/api/v1/friend-requests/60/accept' && options?.method === 'POST') {
      status = 'accepted';
      return null;
    }
    if (path === '/api/v1/friend-requests/60')
      return {
        id: '60',
        fromId: bob.id,
        toId: alice.id,
        message: 'Hi there',
        status,
        createdAt: '2026-11-10 02:00:00',
      };
    if (path === `/api/v1/users/${bob.id}`) return bob;
    return null;
  });
  render(<NotificationCard message={notice('friendRequestCreated')} />, { wrapper: Wrapper });
  expect(await screen.findByText('Hi there')).toBeInTheDocument();
  expect(await screen.findByText('Bob')).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Accept' }));
  expect(request).toHaveBeenCalledWith('/api/v1/friend-requests/60/accept', {
    method: 'POST',
    body: {},
  });
  expect(await screen.findByText('Accepted')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Accept' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: /Send message/ })).toBeInTheDocument();
});

it('renders the connected Agent details inside an agentCreated notification card', async () => {
  const { runtime, Wrapper } = testProviders();
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    if (path.includes('/friends?')) return { items: [], nextCursor: null };
    if (path === '/api/v1/users/88')
      return { id: '88', type: 'agent', nickname: 'Helper Bot', language: 'en' };
    return null;
  });
  const message = {
    id: '10',
    conversationId: '4',
    seq: '2',
    kind: 'system',
    sender: null,
    status: 'normal',
    sentAt: '2026-11-10 02:00:00',
    messageVersion: 1,
    content: { type: 'agentCreated', params: { agentId: '88' } },
  } as unknown as Message;
  render(<NotificationCard message={message} />, { wrapper: Wrapper });
  expect(await screen.findByText('Helper Bot')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: /View Agent/ })).toHaveAttribute('href', '/agents');
});
