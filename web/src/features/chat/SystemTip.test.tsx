import { beforeEach, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { testProviders } from '../../test/providers';
import { i18n, setLanguage } from '../../shared/i18n';
import type { Message, Profile } from '../../shared/protocol/common';
import { MessageView } from './MessageView';
import { lastMessagePreview } from './model';

beforeEach(async () => {
  await setLanguage('en');
});

it('shows a chat event as a centered note without a system sender', () => {
  const { Wrapper } = testProviders();
  const message = {
    id: '1',
    conversationId: '4',
    seq: '1',
    kind: 'system',
    status: 'normal',
    sender: null,
    sentAt: '2026-11-10 11:04:56',
    messageVersion: 1,
    content: { type: 'friendAdded', params: {} },
  } as unknown as Message;
  render(<MessageView message={message} members={[]} />, { wrapper: Wrapper });
  expect(screen.getByRole('note')).toHaveTextContent(i18n.t('system.friendAdded'));
  expect(screen.queryByText(i18n.t('chat.system'))).not.toBeInTheDocument();
  expect(screen.queryByRole('article')).not.toBeInTheDocument();
});

it('renders the conversation-list text from the summary kind, status and preview', () => {
  const t = i18n.t.bind(i18n) as (key: string, options?: Record<string, unknown>) => string;
  expect(lastMessagePreview({ kind: 'system', status: 'normal', preview: 'friendAdded' }, t)).toBe(
    i18n.t('system.friendAdded'),
  );
  expect(lastMessagePreview({ kind: 'system', status: 'normal', preview: 'groupRenamed' }, t)).toBe(
    i18n.t('chat.system'),
  );
  expect(lastMessagePreview({ kind: 'user', status: 'normal', preview: 'hello' }, t)).toBe('hello');
  expect(lastMessagePreview({ kind: 'user', status: 'recalled', preview: '' }, t)).toBe(
    i18n.t('Message recalled'),
  );
});

it('shows a recalled message as a note naming its sender, with no bubble', () => {
  const { Wrapper } = testProviders();
  const message = {
    id: '2',
    conversationId: '4',
    seq: '2',
    kind: 'user',
    status: 'recalled',
    sender: { id: '7' },
    sentAt: '2026-11-10 11:05:00',
    messageVersion: 1,
  } as unknown as Message;
  const ming = {
    id: '7',
    type: 'human',
    nickname: 'Ming',
    language: 'en',
    status: 'active',
  } as Profile;
  render(<MessageView message={message} members={[ming]} />, { wrapper: Wrapper });
  expect(screen.getByRole('note')).toHaveTextContent('Ming recalled a message');
  expect(screen.queryByRole('article')).not.toBeInTheDocument();
  expect(screen.queryByText(i18n.t('Message recalled'))).not.toBeInTheDocument();
});
