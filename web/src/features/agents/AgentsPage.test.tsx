import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within, fireEvent } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClientProvider } from '@tanstack/react-query';
import { I18nextProvider } from 'react-i18next';
import { MemoryRouter } from 'react-router-dom';
import { createRuntime } from '../../app/runtime';
import { RuntimeContext } from '../../app/context';
import { i18n, setLanguage } from '../../shared/i18n';
import { alice, deferred } from '../../test/fixtures';
import { OnboardingGuide } from './OnboardingGuide';
import AgentsPage from './AgentsPage';
import type { AgentsOnboardingCodesData } from '../../shared/protocol/http';
import type { ReactNode } from 'react';

beforeEach(async () => {
  await setLanguage('en');
});
afterEach(() => vi.unstubAllGlobals());
const code = (): AgentsOnboardingCodesData => ({
  code: 'dfc_example',
  operationId: 'op1',
  expiresAt: new Date(Date.now() + 600000).toISOString().slice(0, 19).replace('T', ' '),
  instruction:
    'Connect yourself: follow https://example.org/space/connect.md using onboarding code dfc_example (valid for 10 minutes).',
});
function setup() {
  const runtime = createRuntime();
  runtime.scope.accept(0, alice);
  function Wrapper({ children }: { children: ReactNode }) {
    return (
      <RuntimeContext.Provider value={runtime}>
        <QueryClientProvider client={runtime.queries}>
          <I18nextProvider i18n={i18n}>
            <MemoryRouter>{children}</MemoryRouter>
          </I18nextProvider>
        </QueryClientProvider>
      </RuntimeContext.Provider>
    );
  }
  return { runtime, Wrapper };
}
it('generates a fresh instruction on every opening without caching it', async () => {
  const { runtime, Wrapper } = setup();
  const firstValue = code();
  const secondValue = {
    ...code(),
    code: 'dfc_second',
    operationId: 'op2',
    instruction:
      'Connect yourself: follow https://example.org/space/connect.md using onboarding code dfc_second (valid for 10 minutes).',
  };
  const request = vi
    .spyOn(runtime.api, 'request')
    .mockResolvedValueOnce(firstValue)
    .mockResolvedValueOnce(secondValue);
  const mounted = render(<OnboardingGuide target={{}} onClose={vi.fn()} />, { wrapper: Wrapper });
  expect(await screen.findByLabelText('Connection instruction')).toHaveValue(
    firstValue.instruction,
  );
  expect(screen.queryByText('Waiting for connection')).toBeNull();
  expect(request).toHaveBeenCalledTimes(1);
  mounted.unmount();
  await setLanguage('zh-CN');
  render(<OnboardingGuide target={{}} onClose={vi.fn()} />, { wrapper: Wrapper });
  expect(await screen.findByLabelText('接入指令')).toHaveValue(secondValue.instruction);
  expect(request).toHaveBeenCalledTimes(2);
});
it('lists the supported Agents only when connecting a new Agent', async () => {
  const { runtime, Wrapper } = setup();
  vi.spyOn(runtime.api, 'request').mockResolvedValue(code());
  const first = render(<OnboardingGuide target={{}} onClose={vi.fn()} />, { wrapper: Wrapper });
  const list = await screen.findByText(/^Supported Agents: /);
  expect(list).toHaveTextContent(/^Supported Agents: Codex, Claude, .*, Cursor$/);
  first.unmount();
  await setLanguage('zh-CN');
  const second = render(<OnboardingGuide target={{}} onClose={vi.fn()} />, { wrapper: Wrapper });
  expect(screen.getByText(/^支持的 Agent：/)).toHaveTextContent(
    /^支持的 Agent：Codex、Claude、.*、Cursor$/,
  );
  second.unmount();
  render(<OnboardingGuide target={{ agentId: '2', nickname: 'Nova' }} onClose={vi.fn()} />, {
    wrapper: Wrapper,
  });
  expect(await screen.findByLabelText('接入指令')).toBeVisible();
  expect(screen.queryByText(/^支持的 Agent：/)).toBeNull();
});
it('deduplicates a generation while the guide closes and reopens', async () => {
  const { runtime, Wrapper } = setup();
  const work = deferred<AgentsOnboardingCodesData>();
  const request = vi.spyOn(runtime.api, 'request').mockReturnValue(work.promise);
  const first = render(<OnboardingGuide target={{}} onClose={vi.fn()} />, { wrapper: Wrapper });
  expect(screen.getByRole('status')).toHaveTextContent('Generating instruction');
  first.unmount();
  render(<OnboardingGuide target={{}} onClose={vi.fn()} />, { wrapper: Wrapper });
  work.resolve(code());
  await screen.findByLabelText('Connection instruction');
  expect(request).toHaveBeenCalledTimes(1);
});
it('does not copy expired instructions and disables duplicate regeneration', async () => {
  const { runtime, Wrapper } = setup();
  const work = deferred<AgentsOnboardingCodesData>();
  const request = vi
    .spyOn(runtime.api, 'request')
    .mockResolvedValueOnce({ ...code(), expiresAt: '2020-01-01 00:00:00' })
    .mockReturnValueOnce(work.promise);
  render(<OnboardingGuide target={{}} onClose={vi.fn()} />, { wrapper: Wrapper });
  await screen.findByText('This instruction has expired.');
  expect(screen.queryByRole('button', { name: 'Copy' })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Generate a new code' }));
  expect(screen.getByRole('status')).toHaveTextContent('Generating instruction');
  work.resolve(code());
  await screen.findByLabelText('Connection instruction');
  expect(request).toHaveBeenCalledTimes(2);
});
it('copies the entire instruction and retains selectable text after clipboard rejection', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = setup();
  const initial = code();
  const request = vi.spyOn(runtime.api, 'request').mockResolvedValue(initial);
  const write = vi
    .spyOn(navigator.clipboard, 'writeText')
    .mockRejectedValueOnce(new Error('denied'))
    .mockResolvedValue(undefined);
  render(<OnboardingGuide target={{}} onClose={vi.fn()} />, { wrapper: Wrapper });
  await screen.findByDisplayValue(initial.instruction);
  await user.click(screen.getByRole('button', { name: 'Copy' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Copy failed');
  expect(screen.getByLabelText('Connection instruction')).toHaveValue(initial.instruction);
  expect(request).toHaveBeenCalledTimes(1);
  await user.click(screen.getByRole('button', { name: 'Copy' }));
  expect(await screen.findByRole('button', { name: 'Copied' })).toBeVisible();
  expect(write).toHaveBeenLastCalledWith(initial.instruction);
  expect(screen.getByLabelText('Connection instruction')).toHaveValue(initial.instruction);
  expect(request).toHaveBeenCalledTimes(1);
});
it('targets reconnect at the selected Agent and closes with Escape', async () => {
  const { runtime, Wrapper } = setup();
  const close = vi.fn();
  const request = vi.spyOn(runtime.api, 'request').mockResolvedValue(code());
  render(<OnboardingGuide target={{ agentId: '2', nickname: 'Nova' }} onClose={close} />, {
    wrapper: Wrapper,
  });
  await screen.findByLabelText('Connection instruction');
  expect(request).toHaveBeenCalledWith('/api/v1/agents/2/reconnect', { method: 'POST', body: {} });
  fireEvent.keyDown(document, { key: 'Escape' });
  expect(close).toHaveBeenCalledOnce();
});
function cards(extra: object[] = []) {
  const context = setup();
  const profile = {
    ...alice,
    id: '2',
    type: 'agent',
    nickname: 'Nova',
    bio: 'Original bio',
    owner: { id: '1', nickname: 'Alice' },
  };
  const request = vi
    .spyOn(context.runtime.api, 'request')
    .mockImplementation(async (path, options) => {
      if (options?.method === 'PATCH') {
        Object.assign(profile, options.body);
        return { ...profile };
      }
      if (path === '/api/v1/agents/2/avatar' && options?.method === 'PUT') {
        profile.avatarUrl = '/files/agent-avatar.png';
        return { ...profile };
      }
      if (path === '/api/v1/agents')
        return [
          {
            id: '2',
            nickname: profile.nickname,
            runtime: 'codex',
            status: 'active',
            cleanupStatus: 'none',
            credentialValid: true,
          },
          ...extra,
        ];
      if (path === '/api/v1/users/2') return { ...profile };
      if (path === '/api/v1/conversations/direct/2') return { id: '4' };
      if (path.startsWith('/api/v1/agent-runtimes')) return [];
      return {};
    });
  render(<AgentsPage />, { wrapper: context.Wrapper });
  return { ...context, request };
}
it('keeps only the header connection action when there are no Agents', async () => {
  const { runtime, Wrapper } = setup();
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    if (path === '/api/v1/agents') return [];
    return {};
  });
  render(<AgentsPage />, { wrapper: Wrapper });
  expect(await screen.findByText('No Agents yet')).toBeVisible();
  expect(screen.getAllByRole('button', { name: 'Connect an Agent' })).toHaveLength(1);
});
it('edits one profile field only and cancellation does not submit', async () => {
  const { request } = cards();
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Edit profile' }));
  const name = await screen.findByDisplayValue('Nova');
  expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
  await user.clear(name);
  await user.type(name, 'Changed');
  await user.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(request.mock.calls.filter(([, options]) => options?.method === 'PATCH')).toHaveLength(0);
  expect(screen.queryByRole('dialog')).toBeNull();

  await user.click(screen.getByRole('button', { name: 'Edit profile' }));
  expect(await screen.findByDisplayValue('Nova')).toBeVisible();
  expect(screen.getByLabelText('Bio')).toHaveValue('Original bio');
  await user.clear(screen.getByLabelText('Bio'));
  await user.type(screen.getByLabelText('Bio'), 'New bio');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(request).toHaveBeenCalledWith('/api/v1/agents/2', {
      method: 'PATCH',
      body: { bio: 'New bio' },
    }),
  );
});
it('updates the current chat list when an Agent is renamed', async () => {
  const { runtime } = cards();
  runtime.chat.store.setState({
    conversations: {
      items: [
        {
          id: '4',
          kind: 'direct',
          lastSeq: '0',
          readSeq: '0',
          unread: 0,
          lastMessage: null,
          peer: { id: '2', type: 'agent', nickname: 'Nova', remark: 'My codex' },
        },
      ],
      nextCursor: null,
    },
  });
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Edit profile' }));
  const name = await screen.findByDisplayValue('Nova');
  await user.clear(name);
  await user.type(name, 'codex');
  await user.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() =>
    expect(runtime.chat.store.getState().conversations.items[0].peer).toMatchObject({
      nickname: 'codex',
      remark: 'My codex',
    }),
  );
  expect(runtime.chat.profile('2')?.nickname).toBe('codex');
});
it('shows a saved Agent avatar immediately', async () => {
  const { runtime, request } = cards();
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Edit profile' }));
  const file = new File(['avatar'], 'avatar.png', { type: 'image/png' });
  await user.upload(await screen.findByLabelText('Avatar'), file);

  await waitFor(() =>
    expect(request).toHaveBeenCalledWith('/api/v1/agents/2/avatar', {
      method: 'PUT',
      binary: file,
      headers: { 'Content-Type': 'image/png' },
    }),
  );
  await waitFor(() => expect(runtime.chat.profile('2')?.avatarUrl).toBe('/files/agent-avatar.png'));
  expect(
    screen.getByRole('button', { name: 'Change avatar' }).querySelector('img')?.getAttribute('src'),
  ).toContain('/files/agent-avatar.png');
});
it('preserves unknown status and requires explicit target confirmation before deactivation', async () => {
  const { request } = cards();
  const user = userEvent.setup();
  await screen.findByText('Original bio');
  expect(screen.getAllByText('Status unavailable')).toHaveLength(2);
  expect(screen.getByText('Model')).toBeVisible();
  expect(screen.queryByText('Offline')).toBeNull();
  expect(screen.queryByRole('button', { name: 'Reconnect Agent' })).toBeNull();
  await user.click(screen.getByRole('button', { name: 'More' }));
  const menu = screen.getByRole('menu', { name: 'More' });
  expect(within(menu).getAllByRole('button')).toHaveLength(1);
  await user.click(screen.getByRole('button', { name: 'Deactivate Agent' }));
  const dialog = screen.getByRole('dialog', { name: 'Deactivate Agent' });
  expect(within(dialog).getByText('Nova')).toBeVisible();
  expect(within(dialog).queryByRole('textbox')).toBeNull();
  await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
  expect(request.mock.calls.filter(([, options]) => options?.method === 'DELETE')).toHaveLength(0);
});
it('shows a deactivated Agent without requesting its profile', async () => {
  const { request } = cards([
    {
      id: '3',
      nickname: 'Old',
      runtime: 'claude',
      status: 'deactivated',
      cleanupStatus: 'completed',
      credentialValid: false,
    },
  ]);
  await screen.findByText('Nova');
  expect(await screen.findByText('Old')).toBeInTheDocument();
  expect(request.mock.calls.some(([path]) => path === '/api/v1/users/3')).toBe(false);
  expect(screen.queryByDisplayValue('Old')).toBeNull();
});
it('opens the direct conversation from an Agent card', async () => {
  const { request } = cards();
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'View chat' }));
  await waitFor(() =>
    expect(request).toHaveBeenCalledWith('/api/v1/conversations/direct/2', {
      active: true,
    }),
  );
});
it('disables saving a blank nickname and shows edit failures inside the dialog', async () => {
  const { request } = cards();
  const baseImpl = request.getMockImplementation()!;
  request.mockImplementation(async (path, options) => {
    if (options?.method === 'PATCH') throw new Error('Update rejected');
    return baseImpl(path, options);
  });
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Edit profile' }));
  const dialog = await screen.findByRole('dialog');
  const name = within(dialog).getByLabelText('Display name');
  await user.clear(name);
  await user.type(name, '   ');
  expect(within(dialog).getByRole('button', { name: 'Save' })).toBeDisabled();

  await user.clear(name);
  await user.type(name, 'Updated');
  await user.click(within(dialog).getByRole('button', { name: 'Save' }));
  expect(await within(dialog).findByRole('alert')).toHaveTextContent(
    'The service is temporarily unavailable. Your session has been kept.',
  );
});

it('prefers the friend remark on an Agent card and lets the owner edit it', async () => {
  const context = setup();
  let remark = 'claude';
  const profile = {
    ...alice,
    id: '2',
    type: 'agent' as const,
    nickname: 'alex claude',
    bio: 'Original bio',
    owner: { id: '1', nickname: 'Alice' },
  };
  context.runtime.chat.store.setState({
    conversations: {
      items: [
        {
          id: '4',
          kind: 'direct',
          lastSeq: '0',
          readSeq: '0',
          unread: 0,
          lastMessage: null,
          peer: { id: '2', type: 'agent', nickname: 'alex claude', remark: null },
        },
      ],
      nextCursor: null,
    },
  });
  const request = vi
    .spyOn(context.runtime.api, 'request')
    .mockImplementation(async (path, options) => {
      if (path === '/api/v1/friends/2' && options?.method === 'PATCH') {
        remark = (options.body as { remark: string }).remark;
        return {};
      }
      if (path.startsWith('/api/v1/friends'))
        return { items: [{ user: profile, remark }], nextCursor: null };
      if (path === '/api/v1/agents')
        return [
          {
            id: '2',
            nickname: profile.nickname,
            runtime: 'claude',
            status: 'active',
            cleanupStatus: 'none',
            credentialValid: true,
          },
        ];
      if (path === '/api/v1/users/2') return { ...profile };
      if (path.startsWith('/api/v1/agent-runtimes')) return [];
      return {};
    });
  render(<AgentsPage />, { wrapper: context.Wrapper });

  expect(await screen.findByText('claude')).toBeInTheDocument();
  expect(screen.getByText('Nickname：alex claude')).toBeInTheDocument();

  const user = userEvent.setup();
  await user.click(screen.getByRole('button', { name: 'Edit profile' }));
  const dialog = await screen.findByRole('dialog');
  const remarkInput = within(dialog).getByLabelText('Remark');
  expect(remarkInput).toHaveValue('claude');
  await user.clear(remarkInput);
  await user.type(remarkInput, 'work-claude');
  await user.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() =>
    expect(request).toHaveBeenCalledWith('/api/v1/friends/2', {
      method: 'PATCH',
      body: { remark: 'work-claude' },
    }),
  );
  expect(
    request.mock.calls.some(
      ([path, opts]) => path === '/api/v1/agents/2' && opts?.method === 'PATCH',
    ),
  ).toBe(false);
  expect(context.runtime.chat.store.getState().conversations.items[0].peer?.remark).toBe(
    'work-claude',
  );
  expect(await screen.findByText('work-claude')).toBeInTheDocument();
});

it('shows bio character counts and clamps input at 200 characters in the Agent edit dialog', async () => {
  cards();
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Edit profile' }));
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByText('12/200')).toBeVisible();
  const bio = within(dialog).getByLabelText('Bio');
  fireEvent.change(bio, { target: { value: 'b'.repeat(240) } });
  expect(bio).toHaveValue('b'.repeat(200));
  expect(within(dialog).getByText('200/200')).toBeVisible();
});
