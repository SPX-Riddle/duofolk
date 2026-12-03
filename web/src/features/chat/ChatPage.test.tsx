import { beforeEach, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Route, Routes, useParams } from 'react-router-dom';
import ChatPage from './ChatPage';
import { testProviders } from '../../test/providers';
import { setLanguage } from '../../shared/i18n';
import type { Conversation } from '../../shared/protocol/common';

beforeEach(async () => {
  await setLanguage('en');
});

it('shows a peer avatar the page already knows in the list, or its glyph, and asks for nothing', async () => {
  const { runtime, Wrapper } = testProviders('/chat');
  runtime.chat.store.setState({
    profiles: {
      '2': { id: '2', type: 'human', nickname: 'Ada', language: 'en', avatarUrl: '/files/ada.png' },
    },
    conversations: {
      items: [
        {
          id: '10',
          kind: 'direct',
          peer: { id: '2', type: 'human', nickname: 'Ada' },
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
        },
        {
          id: '11',
          kind: 'direct',
          peer: { id: '3', type: 'human', nickname: 'Bo' },
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
        },
      ] as Conversation[],
      nextCursor: null,
    },
  });
  const request = vi.spyOn(runtime.api, 'request').mockResolvedValue(undefined);
  render(
    <Routes>
      <Route path="/chat" element={<ChatPage />} />
    </Routes>,
    { wrapper: Wrapper },
  );
  const ada = await screen.findByRole('link', { name: /Ada/ });
  expect(ada.querySelector('.avatar img')?.getAttribute('src')).toMatch(/\/files\/ada\.png$/);
  const bo = screen.getByRole('link', { name: /Bo/ });
  expect(bo.querySelector('img')).toBeNull();
  expect(bo.querySelector('.avatar')).toHaveAttribute('data-avatar-kind', 'human');
  expect(bo.querySelector('.avatar svg')).toBeInTheDocument();
  expect(request.mock.calls.map(([path]) => path)).not.toContain('/api/v1/users/2');
  expect(request.mock.calls.map(([path]) => path)).not.toContain('/api/v1/users/3');
});

it('tags a deactivated peer in the list', async () => {
  const { runtime, Wrapper } = testProviders('/chat');
  runtime.chat.store.setState({
    conversations: {
      items: [
        {
          id: '12',
          kind: 'direct',
          peer: { id: '4', type: 'agent', nickname: 'Old codex', status: 'deactivated' },
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
          status: 'readOnly',
        },
        {
          id: '13',
          kind: 'direct',
          peer: { id: '5', type: 'agent', nickname: 'New codex' },
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
        },
      ] as Conversation[],
      nextCursor: null,
    },
  });
  vi.spyOn(runtime.api, 'request').mockResolvedValue(undefined);
  render(
    <Routes>
      <Route path="/chat" element={<ChatPage />} />
    </Routes>,
    { wrapper: Wrapper },
  );
  expect(await screen.findByRole('link', { name: /Old codex/ })).toHaveTextContent('Deactivated');
  expect(screen.getByRole('link', { name: /New codex/ })).not.toHaveTextContent('Deactivated');
});
it('rerenders the conversation avatar when its remembered profile changes', async () => {
  const { runtime, Wrapper } = testProviders('/chat');
  runtime.chat.store.setState({
    profiles: {
      '6': {
        id: '6',
        type: 'agent',
        nickname: 'codex',
        language: 'en',
        avatarUrl: '/files/old.png',
      },
    },
    conversations: {
      items: [
        {
          id: '14',
          kind: 'direct',
          peer: { id: '6', type: 'agent', nickname: 'codex' },
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
        },
      ] as Conversation[],
      nextCursor: null,
    },
  });
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path) =>
    path.startsWith('/api/v1/friends') ? { items: [] } : undefined,
  );
  render(
    <Routes>
      <Route path="/chat" element={<ChatPage />} />
    </Routes>,
    { wrapper: Wrapper },
  );
  const row = await screen.findByRole('link', { name: /codex/ });
  expect(row.querySelector('.avatar img')?.getAttribute('src')).toMatch(/\/files\/old\.png$/);

  act(() =>
    runtime.chat.remember({
      id: '6',
      type: 'agent',
      nickname: 'codex',
      avatarUrl: '/files/new.png',
    }),
  );

  expect(row.querySelector('.avatar img')?.getAttribute('src')).toMatch(/\/files\/new\.png$/);
});
it('fills a conversation avatar from the friend list before the room is opened', async () => {
  const { runtime, Wrapper } = testProviders('/chat');
  runtime.chat.store.setState({
    conversations: {
      items: [
        {
          id: '15',
          kind: 'direct',
          peer: { id: '7', type: 'agent', nickname: 'codex' },
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
        },
      ] as Conversation[],
      nextCursor: null,
    },
  });
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    if (path.startsWith('/api/v1/friends'))
      return {
        items: [
          {
            remark: '',
            user: {
              id: '7',
              type: 'agent',
              nickname: 'codex',
              language: 'en',
              avatarUrl: '/files/friend-avatar.png',
            },
          },
        ],
      };
    return undefined;
  });
  render(
    <Routes>
      <Route path="/chat" element={<ChatPage />} />
    </Routes>,
    { wrapper: Wrapper },
  );

  const row = await screen.findByRole('link', { name: /codex/ });
  await waitFor(() =>
    expect(row.querySelector('.avatar img')?.getAttribute('src')).toMatch(
      /\/files\/friend-avatar\.png$/,
    ),
  );
});

it('places the create button beside the search input and filters conversations in place', async () => {
  const { runtime, Wrapper } = testProviders('/chat');
  runtime.chat.store.setState({
    conversations: {
      items: [
        {
          id: '20',
          kind: 'direct',
          peer: { id: '101', type: 'human', nickname: 'Alice', remark: 'Ali' },
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
        },
        {
          id: '21',
          kind: 'direct',
          peer: { id: '102', type: 'agent', nickname: 'Codex Bot' },
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
        },
      ] as Conversation[],
      nextCursor: null,
    },
  });
  vi.spyOn(runtime.api, 'request').mockResolvedValue({ items: [], nextCursor: null });
  const Opened = () => {
    const { conversationId } = useParams();
    return <div data-testid="opened-chat">{conversationId}</div>;
  };
  render(
    <Routes>
      <Route path="/chat" element={<ChatPage />} />
      <Route path="/chat/:conversationId" element={<Opened />} />
    </Routes>,
    { wrapper: Wrapper },
  );

  const search = screen.getByRole('textbox', { name: 'Search recipients' });
  const create = screen.getByRole('button', { name: 'Create' });
  expect(search.closest('label')?.parentElement).toContainElement(create);

  await userEvent.type(search, 'codex');
  expect(screen.queryByRole('link', { name: /Ali/ })).toBeNull();
  const codexLink = screen.getByRole('link', { name: /Codex Bot/ });
  expect(codexLink).toBeInTheDocument();

  await userEvent.clear(search);
  await userEvent.type(search, 'nobody');
  expect(screen.getByText('No matching chats')).toBeInTheDocument();

  await userEvent.click(screen.getByRole('button', { name: 'Clear search' }));
  expect(search).toHaveValue('');
  expect(screen.getByRole('link', { name: /Ali/ })).toBeInTheDocument();

  await userEvent.type(search, 'codex');
  await userEvent.click(screen.getByRole('link', { name: /Codex Bot/ }));
  expect(await screen.findByTestId('opened-chat')).toHaveTextContent('21');
});

it('shows and searches live friend remarks in the conversation list without refreshing', async () => {
  const { runtime, Wrapper } = testProviders('/chat');
  runtime.chat.store.setState({
    conversations: {
      items: [
        {
          id: '30',
          kind: 'direct',
          peer: { id: '201', type: 'agent', nickname: 'alex claude', remark: null },
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
        },
      ] as Conversation[],
      nextCursor: null,
    },
  });
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    if (path.startsWith('/api/v1/friends'))
      return {
        items: [
          {
            remark: 'claude',
            user: { id: '201', type: 'agent', nickname: 'alex claude', language: 'en' },
          },
        ],
        nextCursor: null,
      };
    return { items: [], nextCursor: null };
  });
  render(
    <Routes>
      <Route path="/chat" element={<ChatPage />} />
    </Routes>,
    { wrapper: Wrapper },
  );

  const row = await screen.findByRole('link', { name: /^claude/ });
  expect(row).toHaveTextContent('claude');
  expect(row).not.toHaveTextContent('alex claude');

  const search = screen.getByRole('textbox', { name: 'Search recipients' });
  await userEvent.type(search, 'claude');
  expect(screen.getByRole('link', { name: /^claude/ })).toBeInTheDocument();

  act(() => runtime.chat.rememberRemark('201', 'my-claude'));
  expect(runtime.chat.store.getState().conversations.items[0].peer?.remark).toBe('my-claude');
});
