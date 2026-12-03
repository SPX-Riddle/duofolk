import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { IdentitySwitcher } from './IdentitySwitcher';
import { testProviders } from '../test/providers';
import { setLanguage } from '../shared/i18n';

beforeEach(async () => {
  await setLanguage('en');
});

it('opens the designed view picker with the owner first and only switchable Agents', async () => {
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
        {
          id: '8',
          nickname: 'Gone',
          runtime: 'pi',
          status: 'deactivated',
          credentialValid: false,
          cleanupStatus: 'completed',
        },
      ];
    if (path.startsWith('/api/v1/agent-runtimes'))
      return [{ agentId: '7', online: true, runtimeStatus: null }];
    return { id: '7', type: 'agent', nickname: 'Nova', language: 'en' };
  });
  render(<IdentitySwitcher />, { wrapper: Wrapper });
  const user = userEvent.setup();
  const trigger = screen.getByRole('button', { name: 'Switch view, currently Alice' });
  expect(trigger).toHaveTextContent('Alice');
  await user.click(trigger);
  const menu = screen.getByRole('dialog', { name: 'Switch view' });
  const self = within(menu).getByRole('button', { name: /Alice\s*You\s*My chats and contacts/ });
  expect(self).toHaveAttribute('aria-pressed', 'true');
  const nova = within(menu).getByRole('button', { name: /Nova/ });
  expect(nova).toBeEnabled();
  expect(await within(nova).findByText(/Online/)).toBeInTheDocument();
  expect(nova).toHaveTextContent('Codex');
  expect(within(menu).queryByText('Gone')).not.toBeInTheDocument();
  expect(within(menu).getByText('My agents').nextSibling).toHaveTextContent('1');
  await user.keyboard('{Escape}');
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(trigger).toHaveFocus();
});

it('shows an Agent avatar the page already knows and asks for nothing, else its glyph', async () => {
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
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path: string) => {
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
        {
          id: '8',
          nickname: 'Orion',
          runtime: 'pi',
          status: 'active',
          credentialValid: true,
          cleanupStatus: 'none',
        },
      ];
    if (path.startsWith('/api/v1/agent-runtimes')) return [];
    return {};
  });
  const view = render(<IdentitySwitcher />, { wrapper: Wrapper });
  // The portrait of the Agent currently viewed, once the Agent list has loaded.
  await waitFor(() =>
    expect(view.container.querySelector('.avatar img')?.getAttribute('src')).toMatch(
      /\/files\/nova\.png$/,
    ),
  );
  await userEvent.setup().click(screen.getByRole('button', { name: /Switch view/ }));
  const menu = screen.getByRole('dialog', { name: 'Switch view' });
  const nova = within(menu).getByRole('button', { name: /Nova/ });
  expect(nova.querySelector('img')?.getAttribute('src')).toMatch(/\/files\/nova\.png$/);
  // An Agent the page knows nothing about falls back to the shared robot glyph.
  const orion = within(menu).getByRole('button', { name: /Orion/ });
  expect(orion.querySelector('img')).toBeNull();
  expect(orion.querySelector('.avatar')).toHaveAttribute('data-avatar-kind', 'agent');
  expect(orion.querySelector('.avatar svg')).toBeInTheDocument();
  expect(request.mock.calls.map(([path]) => path)).not.toContain('/api/v1/users/7');
  expect(request.mock.calls.map(([path]) => path)).not.toContain('/api/v1/users/8');
});
