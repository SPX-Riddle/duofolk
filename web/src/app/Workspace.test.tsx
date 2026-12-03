import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Workspace } from './Workspace';
import { reloadForUpgrade } from './upgrade';
import { testProviders } from '../test/providers';
import { setLanguage } from '../shared/i18n';

beforeEach(async () => {
  await setLanguage('en');
});

it('reloads at once when the server needs a newer page, but not twice within a minute', () => {
  const reload = vi.fn();
  vi.stubGlobal('location', { ...window.location, reload });
  const storage = window.sessionStorage;
  storage.clear();
  expect(reloadForUpgrade(storage, 1_000_000)).toBe(true);
  expect(reloadForUpgrade(storage, 1_030_000)).toBe(false);
  expect(reloadForUpgrade(storage, 1_061_000)).toBe(true);
  expect(reload).toHaveBeenCalledTimes(2);
  vi.unstubAllGlobals();
});

it('badges the other pages with unread messages and pending friend requests', async () => {
  const { runtime, Wrapper } = testProviders('/agents');
  runtime.chat.store.setState({
    conversations: {
      items: [
        { id: '4', kind: 'group', unread: 3, lastMessage: null },
        { id: '5', kind: 'direct', unread: 120, lastMessage: null },
      ] as never,
      nextCursor: null,
    },
  });
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path: string) =>
    path.startsWith('/api/v1/friend-requests')
      ? { items: [{ id: '1' }, { id: '2' }], nextCursor: null }
      : [],
  );
  render(<Workspace />, { wrapper: Wrapper });
  const rail = screen.getAllByRole('navigation')[0]!;
  expect(within(rail).getByRole('link', { name: /Chats/ })).toHaveTextContent('99+');
  expect(await within(rail).findByText('2')).toBe(
    within(rail).getByRole('link', { name: /Contacts/ }).lastChild,
  );
  expect(within(rail).getByRole('link', { name: /My agents/ })).toHaveTextContent(/^My agents$/);
});

it('leaves the badge off the page that is already open', async () => {
  const { runtime, Wrapper } = testProviders('/chat');
  runtime.chat.store.setState({
    conversations: {
      items: [{ id: '4', kind: 'group', unread: 3, lastMessage: null }] as never,
      nextCursor: null,
    },
  });
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path: string) =>
    path.startsWith('/api/v1/friend-requests') ? { items: [{ id: '1' }], nextCursor: null } : [],
  );
  render(<Workspace />, { wrapper: Wrapper });
  const rail = screen.getAllByRole('navigation')[0]!;
  expect(await within(rail).findByText('1')).toBe(
    within(rail).getByRole('link', { name: /Contacts/ }).lastChild,
  );
  expect(within(rail).getByRole('link', { name: /Chats/ })).toHaveTextContent(/^Chats$/);
});

it('shows the viewed Agent avatar from the store, or its default glyph when nothing is known', async () => {
  const { runtime, Wrapper } = testProviders('/chat?asAgent=7');
  runtime.chat.store.setState({
    profiles: {
      '7': {
        id: '7',
        type: 'agent',
        nickname: 'Nova',
        language: 'en',
        avatarUrl: '/files/nova.png',
      },
    },
  });
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path: string) =>
    path === '/api/v1/agents'
      ? [
          {
            id: '7',
            nickname: 'Nova',
            runtime: 'codex',
            status: 'active',
            credentialValid: true,
            cleanupStatus: 'none',
          },
        ]
      : [],
  );
  const view = render(<Workspace />, { wrapper: Wrapper });
  expect(screen.queryByText(/Agent view/)).toBeNull();
  const trigger = screen.getByRole('button', { name: 'Account menu' });
  await waitFor(() =>
    expect(trigger.querySelector('.avatar img')?.getAttribute('src')).toMatch(
      /\/files\/nova\.png$/,
    ),
  );
  expect(request.mock.calls.map(([path]) => path)).not.toContain('/api/v1/users/7');
  // Without a known profile the rail trigger shows the shared robotic Agent glyph.
  runtime.chat.store.setState({ profiles: {} });
  await waitFor(() => expect(trigger.querySelector('.avatar svg')).toBeInTheDocument());
  expect(trigger.querySelector('.avatar')).toHaveAttribute('data-avatar-kind', 'agent');
  view.unmount();
});

it('opens the account menu with view, settings and language controls and restores focus', async () => {
  const { runtime, Wrapper } = testProviders('/chat');
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path: string) => {
    if (path === '/api/v1/agents')
      return [
        {
          id: '7',
          nickname: 'Nova',
          runtime: 'codex',
          status: 'active',
          credentialValid: true,
          cleanupStatus: 'none',
        },
      ];
    if (path === '/api/v1/me')
      return {
        id: '1',
        type: 'human',
        nickname: 'Alice',
        language: 'en',
        email: 'alice@example.com',
      };
    return { items: [], nextCursor: null };
  });
  render(<Workspace />, { wrapper: Wrapper });
  const user = userEvent.setup();
  const trigger = screen.getByRole('button', { name: 'Account menu' });
  await user.click(trigger);
  const menu = await screen.findByRole('menu', { name: 'Account menu' });
  expect(within(menu).getByRole('menuitemradio', { name: /Alice.*You/ })).toHaveAttribute(
    'aria-checked',
    'true',
  );
  expect(within(menu).getByRole('menuitemradio', { name: /Nova/ })).toBeInTheDocument();
  expect(within(menu).getByRole('menuitem', { name: 'Personal center' })).toBeInTheDocument();
  await user.click(within(menu).getByRole('menuitem', { name: /^Language/ }));
  // The languages open beside the menu, and focus starts on the current one.
  const flyout = await screen.findByRole('menu', { name: 'Language' });
  expect(within(flyout).getByRole('menuitemradio', { name: 'English' })).toHaveFocus();
  // The first Escape leaves the flyout and returns to its item.
  await user.keyboard('{Escape}');
  expect(screen.queryByRole('menu', { name: 'Language' })).not.toBeInTheDocument();
  expect(screen.getByRole('menu', { name: 'Account menu' })).toBeInTheDocument();
  expect(within(menu).getByRole('menuitem', { name: /^Language/ })).toHaveFocus();
  await user.keyboard('{Escape}');
  expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  expect(trigger).toHaveFocus();
});

it('enters the language flyout by keyboard and leaves it without closing the menu', async () => {
  const { runtime, Wrapper } = testProviders('/chat');
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path: string) =>
    path === '/api/v1/me'
      ? { id: '1', type: 'human', nickname: 'Alice', language: 'en' }
      : path === '/api/v1/agents'
        ? []
        : { items: [], nextCursor: null },
  );
  render(<Workspace />, { wrapper: Wrapper });
  const user = userEvent.setup();
  await user.click(screen.getByRole('button', { name: 'Account menu' }));
  const menu = await screen.findByRole('menu', { name: 'Account menu' });
  const language = within(menu).getByRole('menuitem', { name: /^Language/ });
  language.focus();
  await user.keyboard('{ArrowRight}');
  const flyout = await screen.findByRole('menu', { name: 'Language' });
  expect(within(flyout).getByRole('menuitemradio', { name: 'English' })).toHaveFocus();
  await user.keyboard('{ArrowUp}');
  expect(within(flyout).getByRole('menuitemradio', { name: '简体中文' })).toHaveFocus();
  await user.keyboard('{ArrowLeft}');
  expect(screen.queryByRole('menu', { name: 'Language' })).not.toBeInTheDocument();
  expect(language).toHaveFocus();
  // Cycling the menu skips the flyout's items; a press elsewhere in the menu closes it.
  await user.click(language);
  await screen.findByRole('menu', { name: 'Language' });
  const center = within(menu).getByRole('menuitem', { name: 'Personal center' });
  center.focus();
  await user.keyboard('{ArrowDown}');
  expect(language).toHaveFocus();
  await user.click(within(menu).getByText('Switch view'));
  expect(screen.queryByRole('menu', { name: 'Language' })).not.toBeInTheDocument();
  expect(screen.getByRole('menu', { name: 'Account menu' })).toBeInTheDocument();
});
