import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemberPicker } from './MemberPicker';
import { CreateGroup } from './CreateGroup';
import { testProviders } from '../../test/providers';
import { alice, bob, deferred } from '../../test/fixtures';
import { setLanguage } from '../../shared/i18n';
beforeEach(async () => {
  await setLanguage('en');
});
it('excludes other owners Agents, the creator and current members, preserving selection through filtering', async () => {
  const { runtime, Wrapper } = testProviders();
  const user = userEvent.setup();
  const select = vi.fn();
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path) =>
    path === '/api/v1/agents'
      ? [
          { id: '3', nickname: 'Nova', status: 'active' },
          { id: '5', nickname: 'Banned', status: 'banned' },
        ]
      : {
          items: [
            { user: alice, remark: '' },
            { user: bob, remark: 'Bobby' },
            {
              user: { ...bob, id: '4', type: 'agent', nickname: 'Other agent', owner: { id: '6' } },
              remark: '',
            },
          ],
          nextCursor: null,
        },
  );
  render(<MemberPicker onSelect={select} exclude={['5']} />, { wrapper: Wrapper });
  await user.click(await screen.findByRole('checkbox', { name: /Bobby/ }));
  expect(screen.queryByText('Other agent')).toBeNull();
  expect(screen.queryByText('Alice')).toBeNull();
  await user.type(screen.getByRole('textbox'), 'Nova');
  expect(screen.getByRole('button', { name: 'Remove Bobby' })).toBeVisible();
  await user.click(screen.getByRole('checkbox', { name: /Nova/ }));
  expect(select).toHaveBeenLastCalledWith(['2', '3']);
});
it('rejects blank and overlong group names and locks duplicate submits while creation is pending', async () => {
  const { runtime, Wrapper } = testProviders();
  const user = userEvent.setup();
  const pending = deferred<unknown>();
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path, options) => {
    if (options?.method === 'POST') return pending.promise;
    if (path === '/api/v1/agents') return [];
    return { items: [{ user: bob, remark: '' }], nextCursor: null };
  });
  render(<CreateGroup />, { wrapper: Wrapper });
  await user.click(screen.getByRole('button', { name: 'Create group' }));
  const dialog = within(screen.getByRole('dialog'));
  await user.click(await screen.findByRole('checkbox', { name: /Bob/ }));
  await user.type(screen.getByRole('textbox', { name: /Group name/ }), '   ');
  expect(dialog.getByRole('button', { name: 'Create group' })).toBeDisabled();
  await user.clear(screen.getByRole('textbox', { name: /Group name/ }));
  await user.type(screen.getByRole('textbox', { name: /Group name/ }), 'a'.repeat(33));
  expect(dialog.getByRole('button', { name: 'Create group' })).toBeDisabled();
  await user.clear(screen.getByRole('textbox', { name: /Group name/ }));
  await user.type(screen.getByRole('textbox', { name: /Group name/ }), 'Team');
  await user.click(dialog.getByRole('button', { name: 'Create group' }));
  expect(dialog.getByRole('button', { name: 'Please wait…' })).toBeDisabled();
  expect(dialog.getByText('2 members, including you')).toBeVisible();
  expect(request.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
});
