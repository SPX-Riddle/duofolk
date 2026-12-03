import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { testProviders } from '../../test/providers';
import { setLanguage } from '../../shared/i18n';
import { bob, deferred } from '../../test/fixtures';
import { FriendRequestCard } from './FriendRequestCard';
beforeEach(async () => {
  await setLanguage('en');
});
it('waits for the authoritative request state and targets Agent-specific decisions', async () => {
  const { runtime, Wrapper } = testProviders();
  const user = userEvent.setup();
  const pending = deferred<unknown>();
  let status = 'pending';
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (_path, options) => {
    if (options?.method === 'POST') {
      await pending.promise;
      status = 'accepted';
      return null;
    }
    return {
      id: '7',
      fromId: '2',
      toId: '3',
      message: 'Hello',
      status,
      createdAt: '2026-11-09 00:00:00',
      peer: bob,
    };
  });
  const friendOf = (id: string) =>
    status === 'accepted' && id === bob.id ? { user: bob, remark: '' } : undefined;
  render(<FriendRequestCard id="7" agentId="3" friendOf={friendOf} />, { wrapper: Wrapper });
  await user.click(await screen.findByRole('button', { name: 'Accept' }));
  expect(screen.getByRole('button', { name: 'Accept' })).toBeDisabled();
  expect(screen.getByText('Pending')).toBeVisible();
  pending.resolve(null);
  await screen.findByText('You are now friends');
  expect(request).toHaveBeenCalledWith('/api/v1/agents/3/friend-requests/7/accept', {
    method: 'POST',
    body: { remark: '' },
  });
  expect(await screen.findByRole('button', { name: 'View chat' })).toBeVisible();
  expect(screen.queryByRole('button', { name: 'Accept' })).toBeNull();
  expect(screen.queryByText('Hello')).toBeNull();
});
it('retains actions after failure and never exposes withdraw for another sender', async () => {
  const { runtime, Wrapper } = testProviders();
  const user = userEvent.setup();
  vi.spyOn(runtime.api, 'request').mockImplementation(async (_path, options) => {
    if (options?.method === 'POST') throw new Error('offline');
    return {
      id: '7',
      fromId: '2',
      toId: '1',
      message: 'Hello',
      status: 'pending',
      createdAt: '2026-11-09 00:00:00',
      peer: bob,
    };
  });
  render(<FriendRequestCard id="7" />, { wrapper: Wrapper });
  await user.click(await screen.findByRole('button', { name: 'Reject' }));
  await screen.findByRole('alert');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Accept' })).toBeEnabled());
  expect(screen.queryByRole('button', { name: 'Withdraw' })).toBeNull();
});

const request = (status: string, fromId = '2', toId = '1', peer: unknown = bob) => ({
  id: '7',
  fromId,
  toId,
  message: 'Hello',
  status,
  createdAt: '2026-11-09 00:00:00',
  peer,
});

/** The card reads the counterpart from the request itself, never from the user endpoint. */
const readsUsers = (spy: { mock: { calls: unknown[][] } }) =>
  spy.mock.calls.some(([path]) => String(path).startsWith('/api/v1/users'));

it('shows an incoming pending request as a profile with request details', async () => {
  const { runtime, Wrapper } = testProviders();
  const spy = vi
    .spyOn(runtime.api, 'request')
    .mockImplementation(async () => request('pending', '2', '1', { ...bob, bio: 'Builds agents' }));
  render(<FriendRequestCard id="7" />, { wrapper: Wrapper });
  expect(await screen.findByRole('heading', { name: 'Bob' })).toBeVisible();
  expect(screen.getByText('duofolk ID：2')).toBeVisible();
  expect(screen.getByText('Builds agents')).toBeVisible();
  expect(screen.getByText('Hello')).toBeVisible();
  expect(screen.getByText('Pending')).toBeVisible();
  expect(screen.getByRole('button', { name: 'Accept' })).toBeVisible();
  expect(readsUsers(spy)).toBe(false);
});

it('keeps a request whose counterpart no longer exists actionable under its ID', async () => {
  const { runtime, Wrapper } = testProviders();
  const spy = vi
    .spyOn(runtime.api, 'request')
    .mockImplementation(async () => ({ ...request('pending'), peer: undefined }));
  render(<FriendRequestCard id="7" />, { wrapper: Wrapper });
  expect(await screen.findByRole('heading', { name: '2' })).toBeVisible();
  expect(screen.getByRole('button', { name: 'Accept' })).toBeVisible();
  expect(readsUsers(spy)).toBe(false);
});

it('shows the current friend profile for a processed request', async () => {
  const { runtime, Wrapper } = testProviders();
  vi.spyOn(runtime.api, 'request').mockImplementation(async () => request('accepted'));
  render(<FriendRequestCard id="7" friendOf={() => ({ user: bob, remark: 'Bobby' })} />, {
    wrapper: Wrapper,
  });
  expect(await screen.findByRole('heading', { name: 'Bobby' })).toBeVisible();
  expect(screen.getByRole('button', { name: 'Send message' })).toBeVisible();
  expect(screen.getByRole('button', { name: 'Remove friend' })).toBeVisible();
  expect(screen.queryByText('Hello')).toBeNull();
  expect(screen.queryByText('Accepted')).toBeNull();
});

it('offers to add a former contact again only when the friend list is complete', async () => {
  const { runtime, Wrapper } = testProviders();
  const user = userEvent.setup();
  const onAddFriend = vi.fn();
  const spy = vi
    .spyOn(runtime.api, 'request')
    .mockImplementation(async () => request('accepted', '1', '2'));
  const { rerender } = render(
    <FriendRequestCard id="7" friendOf={() => undefined} onAddFriend={onAddFriend} />,
    { wrapper: Wrapper },
  );
  await user.click(await screen.findByRole('button', { name: 'Add friend' }));
  expect(onAddFriend).toHaveBeenCalledWith(bob);
  expect(readsUsers(spy)).toBe(false);
  expect(screen.queryByRole('button', { name: 'Remove friend' })).toBeNull();
  rerender(
    <FriendRequestCard
      id="7"
      friendOf={() => undefined}
      friendsComplete={false}
      onAddFriend={onAddFriend}
    />,
  );
  expect(screen.queryByRole('button', { name: 'Add friend' })).toBeNull();
});
it('sends the remark set on a pending request with the acceptance', async () => {
  const { runtime, Wrapper } = testProviders();
  const user = userEvent.setup();
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (_path, options) => {
    if (options?.method === 'POST') return null;
    return {
      id: '7',
      fromId: '2',
      toId: '1',
      message: 'Hello',
      status: 'pending',
      createdAt: '2026-11-09 00:00:00',
      peer: bob,
    };
  });
  render(<FriendRequestCard id="7" />, { wrapper: Wrapper });
  await user.click(await screen.findByRole('button', { name: /Add a remark/ }));
  await user.type(screen.getByRole('textbox', { name: 'Remark' }), 'Coworker{Enter}');
  expect(await screen.findByRole('heading', { name: 'Coworker' })).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Accept' }));
  expect(request).toHaveBeenCalledWith('/api/v1/friend-requests/7/accept', {
    method: 'POST',
    body: { remark: 'Coworker' },
  });
});
