import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { AddFriend } from './AddFriend';
import { testProviders } from '../../test/providers';
import { alice } from '../../test/fixtures';
import { setLanguage } from '../../shared/i18n';

beforeEach(async () => {
  await setLanguage('en');
});

const person = (id: string, nickname: string, extra = {}) => ({
  id,
  type: 'human' as const,
  nickname,
  language: 'en' as const,
  ...extra,
});

it('searches first and opens the request form only for the chosen person', async () => {
  const { runtime, Wrapper } = testProviders('/contacts');
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path, options) => {
    if (path.includes('/friends?')) return { items: [], nextCursor: null };
    if (path.startsWith('/api/v1/users/search'))
      return {
        items: [
          person('2', 'Sam', { bio: 'Product designer in Shanghai' }),
          person('3', 'Sam', { type: 'agent', owner: { id: '9', nickname: 'Lee' } }),
          person('4', 'Friend'),
          person('5', 'Asker'),
          { ...alice },
        ],
        nextCursor: null,
      };
    if (path.startsWith('/api/v1/friend-requests') && options?.method === 'POST')
      return {
        id: '70',
        fromId: alice.id,
        toId: '2',
        message: '',
        status: 'pending',
        createdAt: '2026-11-10 10:00:00',
      };
    if (path.startsWith('/api/v1/friend-requests'))
      return {
        items: [
          {
            id: '60',
            fromId: '5',
            toId: alice.id,
            message: 'hi',
            status: 'pending',
            createdAt: '2026-11-10 09:00:00',
          },
        ],
        nextCursor: null,
      };
    return null;
  });
  const onOpenRequest = vi.fn();
  render(
    <AddFriend
      friendIds={new Set(['4'])}
      onChat={vi.fn()}
      onOpenRequest={onOpenRequest}
      onBack={vi.fn()}
    />,
    { wrapper: Wrapper },
  );
  const user = userEvent.setup();
  expect(screen.queryByRole('list')).not.toBeInTheDocument();
  await user.type(screen.getByRole('textbox', { name: 'Nickname or duofolk ID' }), 'Sam{Enter}');
  const rows = within(await screen.findByRole('list', { name: 'Search results' })).getAllByRole(
    'listitem',
  );
  expect(rows).toHaveLength(5);
  expect(rows[0]).toHaveTextContent('Product designer in Shanghai');
  expect(rows[1]).toHaveTextContent('Owner: Lee');
  expect(rows[1]).toHaveTextContent('No bio yet');
  expect(within(rows[2]).getByRole('button', { name: 'Send message' })).toBeInTheDocument();
  await user.click(within(rows[3]).getByRole('button', { name: 'View request' }));
  expect(onOpenRequest).toHaveBeenCalledWith('60');
  expect(rows[4]).toHaveTextContent('This is you');
  expect(screen.queryByRole('button', { name: 'Send request' })).not.toBeInTheDocument();

  await user.click(within(rows[0]).getByRole('button', { name: 'Add' }));
  expect(screen.getByRole('heading', { name: 'Add friend request' })).toBeInTheDocument();
  expect(screen.getByRole('textbox', { name: /Request message/ })).toHaveValue("I'm Alice");
  await user.type(screen.getByRole('textbox', { name: /Remark/ }), 'Sam from work');
  await user.click(screen.getByRole('button', { name: 'Send request' }));
  expect(request).toHaveBeenCalledWith('/api/v1/friend-requests', {
    method: 'POST',
    body: { targetId: '2', message: "I'm Alice", remark: 'Sam from work' },
  });
  expect(await screen.findByText('Friend request sent')).toBeInTheDocument();
  expect(screen.getByRole('heading', { name: 'Add friend' })).toBeInTheDocument();
});
