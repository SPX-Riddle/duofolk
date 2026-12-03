import { beforeEach, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { testProviders } from '../../test/providers';
import { setLanguage } from '../../shared/i18n';
import type { Message } from '../../shared/protocol/common';
import { alice, withFriends } from '../../test/fixtures';
import { MessageInteractions } from './MessageInteractions';
import { MessageView } from './MessageView';
import { Composer } from './Composer';
import { ForwardMessages } from './ForwardMessages';
import { ForwardedRecord } from './ForwardedRecord';

const source: Message = {
  id: '10',
  conversationId: '4',
  seq: '2',
  kind: 'user',
  status: 'normal',
  sender: { id: alice.id, type: 'human' },
  sentAt: '2026-11-09 01:00:00',
  messageVersion: 1,
  content: { format: 'markdown', text: 'Original message', mentions: [], attachments: [] },
};
beforeEach(async () => {
  await setLanguage('en');
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe() {}
      disconnect() {}
    },
  );
});
it('shows one toolbar, sends quote IDs and preserves drafts when selection is cancelled', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = testProviders();
  runtime.ui.setState({ connection: { status: 'ready', showReconnecting: false } });
  runtime.chat.draft('4', 'my draft');
  const send = vi.spyOn(runtime.chat, 'send').mockReturnValue('send-key');
  render(
    <MessageInteractions>
      <div className="timeline">
        <MessageView message={source} members={[alice]} />
        <MessageView message={{ ...source, id: '11' }} members={[alice]} />
      </div>
      <Composer id="4" members={[alice]} group={false} />
    </MessageInteractions>,
    { wrapper: Wrapper },
  );
  const messages = screen.getAllByRole('article');
  fireEvent.pointerEnter(messages[0]);
  expect(screen.getAllByRole('toolbar')).toHaveLength(1);
  fireEvent.pointerEnter(messages[1]);
  expect(within(messages[0]).queryByRole('toolbar')).toBeNull();
  await user.click(screen.getByRole('button', { name: 'Reply' }));
  expect(screen.getByRole('button', { name: 'Cancel reply' })).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Send' }));
  expect(send).toHaveBeenCalledWith(
    '4',
    expect.objectContaining({ text: 'my draft', quoteMessageId: '11' }),
  );
  fireEvent.pointerEnter(messages[0]);
  await user.click(screen.getByRole('button', { name: 'More' }));
  // Forward lives on the toolbar itself, so the menu does not repeat it.
  expect(screen.getAllByRole('button', { name: 'Forward' })).toHaveLength(1);
  await user.click(screen.getByRole('button', { name: 'Select messages' }));
  expect(screen.getByRole('checkbox', { name: 'Select message 10' })).toBeChecked();
  expect(screen.queryByRole('textbox', { name: 'Message' })).toBeNull();
  await user.click(screen.getByRole('button', { name: 'Cancel selection' }));
  expect(screen.getByRole('textbox', { name: 'Message' })).toHaveValue('my draft');
});
it('sets reaction membership and never exposes mutation controls in an Agent view', async () => {
  const { runtime, Wrapper } = testProviders();
  const request = vi
    .spyOn(runtime.api, 'request')
    .mockImplementation(withFriends(async () => null));
  const message = {
    ...source,
    reactions: [{ emoji: '👍', count: 1, mine: true, userIds: [alice.id] }],
  };
  const result = render(
    <MessageInteractions>
      <MessageView message={message} members={[alice]} />
    </MessageInteractions>,
    { wrapper: Wrapper },
  );
  await userEvent.click(screen.getByRole('button', { name: '👍 1' }));
  expect(request).toHaveBeenCalledWith('/api/v1/conversations/4/messages/10/reaction', {
    method: 'PUT',
    body: { emoji: '👍', active: false },
  });
  result.rerender(
    <MessageInteractions>
      <MessageView message={message} members={[alice]} asAgent="3" />
    </MessageInteractions>,
  );
  expect(screen.getByRole('button', { name: '👍 1' })).toBeDisabled();
  expect(screen.queryByRole('button', { name: 'Message actions' })).toBeNull();
});
it('retries only unsettled forwarding requests with the same ID and preserves destination drafts', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = testProviders();
  runtime.ui.setState({ connection: { status: 'ready', showReconnecting: false } });
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    if (path.startsWith('/api/v1/friends'))
      return { items: [{ user: { ...alice, id: '2', nickname: 'Bob' } }], nextCursor: null };
    if (path.startsWith('/api/v1/conversations/direct')) return { id: '9' };
    return { items: [], nextCursor: null };
  });
  runtime.chat.draft('9', 'Keep destination draft');
  const send = vi
    .spyOn(runtime.chat, 'send')
    .mockReturnValueOnce('first')
    .mockReturnValueOnce('second');
  const resend = vi.spyOn(runtime.chat, 'resend').mockImplementation(() => {});
  vi.spyOn(runtime.chat, 'waitForSend').mockImplementation(async (key) => {
    if (key === 'first') runtime.chat.store.setState({ accepted: { first: true } });
    else if (!resend.mock.calls.length) throw new Error('Unconfirmed');
  });
  const close = vi.fn();
  render(
    <ForwardMessages
      source={{ conversationId: '4', messageIds: ['10', '11'], mode: 'individual' }}
      onClose={close}
    />,
    { wrapper: Wrapper },
  );
  await user.click(await screen.findByRole('checkbox', { name: 'Bob' }));
  await user.click(screen.getByRole('button', { name: 'Send (1)' }));
  await waitFor(() =>
    expect(screen.getByRole('button', { name: 'Retry unsent recipients' })).toBeEnabled(),
  );
  // A partial failure keeps the dialog open; once everything is delivered it closes itself.
  expect(close).not.toHaveBeenCalledWith(true);
  await user.click(screen.getByRole('button', { name: 'Retry unsent recipients' }));
  await waitFor(() => expect(close).toHaveBeenCalledWith(true));
  expect(send).toHaveBeenCalledTimes(2);
  expect(send.mock.calls.every((call) => call[2] === true)).toBe(true);
  expect(resend).toHaveBeenCalledExactlyOnceWith('second');
  expect(runtime.chat.store.getState().drafts['9']).toBe('Keep destination draft');
});
it('loads merged records inside the chat pane and keeps private fields out of rendering', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = testProviders();
  const request = vi.spyOn(runtime.api, 'request').mockResolvedValue({
    items: [
      {
        index: 0,
        available: true,
        senderName: 'Bob',
        text: 'Shared body',
        attachments: [],
        thinking: 'PRIVATE',
      },
    ],
    nextCursor: null,
  });
  render(
    <section className="room">
      <ForwardedRecord
        message={source}
        record={{ count: 1, preview: [{ senderName: 'Bob', text: 'Shared body' }] }}
        asAgent="3"
      />
    </section>,
    { wrapper: Wrapper },
  );
  await user.click(screen.getByRole('button', { name: /Chat record/ }));
  const dialog = screen.getByRole('dialog');
  expect(dialog.closest('.room')).not.toBeNull();
  expect(await within(dialog).findByText('Shared body')).toBeVisible();
  expect(within(dialog).queryByText('PRIVATE')).toBeNull();
  expect(request.mock.calls[0][0]).toContain('asAgent=3');
});

it('quotes several messages in pick order and sends them together', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = testProviders();
  runtime.ui.setState({ connection: { status: 'ready', showReconnecting: false } });
  runtime.chat.draft('4', 'both');
  const send = vi.spyOn(runtime.chat, 'send').mockReturnValue('send-key');
  render(
    <MessageInteractions>
      <div className="timeline">
        <MessageView message={source} members={[alice]} />
        <MessageView message={{ ...source, id: '11' }} members={[alice]} />
      </div>
      <Composer id="4" members={[alice]} group={false} />
    </MessageInteractions>,
    { wrapper: Wrapper },
  );
  const messages = screen.getAllByRole('article');
  fireEvent.pointerEnter(messages[1]);
  await user.click(screen.getByRole('button', { name: 'Reply' }));
  fireEvent.pointerEnter(messages[0]);
  await user.click(screen.getByRole('button', { name: 'Reply' }));
  fireEvent.pointerEnter(messages[1]);
  await user.click(screen.getByRole('button', { name: 'Reply' }));
  expect(screen.getAllByRole('button', { name: 'Cancel reply' })).toHaveLength(2);
  await user.click(screen.getByRole('button', { name: 'Send' }));
  expect(send).toHaveBeenCalledWith(
    '4',
    expect.objectContaining({ quoteMessageIds: ['11', '10'] }),
  );
  expect(screen.queryByRole('button', { name: 'Cancel reply' })).toBeNull();
});

it('never offers the chat being forwarded from, as a group or as its direct peer', async () => {
  const { runtime, Wrapper } = testProviders();
  const peer = { ...alice, id: '2', nickname: 'Bob' };
  vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    if (path.startsWith('/api/v1/friends'))
      return {
        items: [{ user: peer }, { user: { ...alice, id: '5', nickname: 'Cleo' } }],
        nextCursor: null,
      };
    if (path.startsWith('/api/v1/conversations?'))
      return {
        items: [
          { id: '4', kind: 'direct', peer: { id: '2', type: 'human', nickname: 'Bob' } },
          { id: '7', kind: 'group', name: 'Team', status: 'active' },
          { id: '8', kind: 'group', name: 'Here', status: 'active' },
        ].map((item) => ({
          ...item,
          lastSeq: '1',
          readSeq: '1',
          unread: 0,
          lastMessage: null,
          viewVersion: 1,
        })),
        nextCursor: null,
      };
    return { items: [] };
  });
  const view = render(
    <ForwardMessages
      source={{ conversationId: '4', messageIds: ['10'], mode: 'individual' }}
      onClose={vi.fn()}
    />,
    { wrapper: Wrapper },
  );
  expect(await screen.findByRole('checkbox', { name: 'Team' })).toBeVisible();
  expect(screen.getByRole('checkbox', { name: 'Cleo' })).toBeVisible();
  expect(screen.queryByRole('checkbox', { name: 'Bob' })).toBeNull();
  view.unmount();
  render(
    <ForwardMessages
      source={{ conversationId: '8', messageIds: ['10'], mode: 'individual' }}
      onClose={vi.fn()}
    />,
    { wrapper: Wrapper },
  );
  expect(await screen.findByRole('checkbox', { name: 'Bob' })).toBeVisible();
  expect(screen.queryByRole('checkbox', { name: 'Here' })).toBeNull();
});
