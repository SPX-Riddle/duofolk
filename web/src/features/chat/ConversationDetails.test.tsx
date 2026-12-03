import { beforeEach, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type { Conversation } from '../../shared/protocol/common';
import type { ConversationsMembersData } from '../../shared/protocol/http';
import { setLanguage } from '../../shared/i18n';
import { alice, bob } from '../../test/fixtures';
import { testProviders } from '../../test/providers';
import { ConversationDetails } from './ConversationDetails';

type Member = ConversationsMembersData['items'][number];
const carol = { ...bob, id: '3', nickname: 'Carol' };
const member = (user: Member['user'], role: Member['role'], membershipId: string): Member => ({
  user,
  role,
  membershipId,
  visibleFromSeq: '1',
});
const group = (status: Conversation['status'] = 'active'): Conversation => ({
  id: '9',
  kind: 'group',
  name: 'Weekend',
  memberCount: 3,
  status,
  lastSeq: '1',
  readSeq: '1',
  unread: 0,
  lastMessage: null,
});

beforeEach(async () => {
  await setLanguage('en');
});

function open(conversation: Conversation, members: Member[]) {
  const { runtime, Wrapper } = testProviders();
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path: string) => {
    if (path.startsWith('/api/v1/presence')) return { items: [] };
    if (path.startsWith('/api/v1/friends')) return { items: [], nextCursor: null };
    return null;
  });
  render(
    <ConversationDetails
      conversation={conversation}
      members={members}
      search={(_close, trigger) => trigger}
    />,
    { wrapper: Wrapper },
  );
  fireEvent.click(screen.getByRole('button', { name: 'Conversation details' }));
  return { request, panel: screen.getByRole('complementary') };
}

it('lets the owner remove others only after confirmation and never offers self-removal', async () => {
  // Join order puts Carol before Bob even though she is listed later.
  const { request, panel } = open(group(), [
    member(bob, 'member', '20'),
    member(alice, 'owner', '1'),
    member(carol, 'member', '10'),
  ]);
  const names = within(panel)
    .getAllByRole('button', { name: /profile$/ })
    .map((button) => button.getAttribute('aria-label'));
  expect(names).toEqual(['Alice profile', 'Carol profile', 'Bob profile']);
  expect(within(panel).queryByRole('button', { name: 'Remove Alice' })).toBeNull();
  fireEvent.click(within(panel).getByRole('button', { name: 'Remove Bob' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
  expect(request).not.toHaveBeenCalledWith('/api/v1/conversations/9/members/2', expect.anything());
  fireEvent.click(within(panel).getByRole('button', { name: 'Remove Bob' }));
  fireEvent.click(
    within(await screen.findByRole('dialog')).getByRole('button', { name: 'Remove from group' }),
  );
  await waitFor(() =>
    expect(request).toHaveBeenCalledWith('/api/v1/conversations/9/members/2', {
      method: 'DELETE',
    }),
  );
});

it('gives ordinary members leave and invite but no owner controls', () => {
  const { panel } = open(group(), [member(bob, 'owner', '1'), member(alice, 'member', '2')]);
  expect(within(panel).queryByRole('button', { name: /^Remove / })).toBeNull();
  expect(within(panel).queryByRole('button', { name: 'Dissolve group' })).toBeNull();
  expect(within(panel).queryByRole('button', { name: 'Edit group name' })).toBeNull();
  expect(within(panel).getByRole('button', { name: 'Leave group' })).toBeInTheDocument();
  expect(within(panel).getByRole('button', { name: 'Invite' })).toBeInTheDocument();
});

it('keeps history search and hiding in a dissolved group without member mutations', () => {
  const { panel } = open(group('dissolved'), [
    member(alice, 'owner', '1'),
    member(bob, 'member', '2'),
  ]);
  expect(within(panel).queryByRole('button', { name: 'Remove Bob' })).toBeNull();
  expect(within(panel).queryByRole('button', { name: 'Invite' })).toBeNull();
  expect(within(panel).queryByRole('button', { name: 'Leave group' })).toBeNull();
  expect(within(panel).getByRole('button', { name: 'Search this chat' })).toBeInTheDocument();
  expect(within(panel).getByRole('button', { name: 'Hide conversation' })).toBeInTheDocument();
});

it('renames in place only on Enter outside composition and validates the trimmed name', async () => {
  const { request, panel } = open(group(), [member(alice, 'owner', '1')]);
  fireEvent.click(within(panel).getByRole('button', { name: 'Edit group name' }));
  const input = within(panel).getByRole('textbox', { name: 'Group name' });
  fireEvent.change(input, { target: { value: '   ' } });
  expect(within(panel).getByRole('button', { name: 'Save group name' })).toBeDisabled();
  fireEvent.change(input, { target: { value: ' River trip ' } });
  fireEvent.keyDown(input, { key: 'Enter', isComposing: true });
  fireEvent.blur(input);
  expect(request).not.toHaveBeenCalledWith('/api/v1/conversations/9', expect.anything());
  fireEvent.keyDown(input, { key: 'Enter' });
  await waitFor(() =>
    expect(request).toHaveBeenCalledWith('/api/v1/conversations/9', {
      method: 'PATCH',
      body: { name: 'River trip' },
    }),
  );
});

it('shows the peer profile and history search for a direct chat', () => {
  const { panel } = open(
    {
      ...group(),
      kind: 'direct',
      name: undefined,
      peer: { id: bob.id, type: 'human', nickname: bob.nickname },
    },
    [member(alice, 'member', '1'), member({ ...bob, bio: 'Hiking' }, 'member', '2')],
  );
  expect(within(panel).getByRole('heading', { name: 'Profile' })).toBeInTheDocument();
  expect(within(panel).getByText('Hiking')).toBeInTheDocument();
  expect(within(panel).getByText(bob.id)).toBeInTheDocument();
  expect(within(panel).getByRole('button', { name: 'Search this chat' })).toBeInTheDocument();
  expect(within(panel).queryByRole('button', { name: 'Leave group' })).toBeNull();
});

it('works as a drawer toggled by the trigger and closed by clicks outside it', async () => {
  const { panel } = open(group(), [member(alice, 'owner', '1')]);
  const trigger = screen.getByRole('button', { name: 'Conversation details' });
  expect(within(panel).queryByRole('button', { name: /close/i })).toBeNull();
  fireEvent.pointerDown(panel);
  expect(trigger).toHaveAttribute('aria-expanded', 'true');
  fireEvent.pointerDown(document.body);
  expect(trigger).toHaveAttribute('aria-expanded', 'false');
  await waitFor(() => expect(screen.queryByRole('complementary')).toBeNull());
  fireEvent.click(trigger);
  expect(trigger).toHaveAttribute('aria-expanded', 'true');
  fireEvent.click(trigger);
  expect(trigger).toHaveAttribute('aria-expanded', 'false');
});
