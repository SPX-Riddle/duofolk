import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { testProviders } from '../../test/providers';
import { setLanguage } from '../../shared/i18n';
import { LocalSend, LocalSends } from './LocalSends';
import type { Intent } from './model';

beforeEach(async () => {
  await setLanguage('en');
  localStorage.clear();
});
afterEach(() => {
  vi.useRealTimers();
  localStorage.clear();
  vi.restoreAllMocks();
});
const frame = (text: string, conversationId = '9') => ({
  type: 'sendMessage' as const,
  id: text,
  data: {
    conversationId,
    clientRequestId: text,
    requestCreatedAt: '2026-11-11 10:00:00',
    content: { format: 'markdown' as const, text, mentions: [], attachmentIds: [] },
  },
});
const placedIntent = () =>
  intent({
    frame: frame('placed'),
    message: { id: '50', seq: '7', sentAt: '2026-11-11 10:00:01' },
  });
const intent = (patch: Partial<Intent> & { frame: Intent['frame'] }): Intent => ({
  status: 'pending',
  createdAt: Date.now(),
  ...patch,
});
it('marks a refused send, offers the friendship again and only deletion for the rest', async () => {
  const { runtime, Wrapper } = testProviders();
  const request = vi.spyOn(runtime.api, 'request').mockResolvedValue({ status: 'pending' });
  const discard = vi.spyOn(runtime.chat, 'discard').mockImplementation(() => {});
  runtime.chat.store.setState({
    intents: {
      '1-are you there': intent({ frame: frame('are you there'), status: 'failed', error: 20013 }),
      '2-too long': intent({ frame: frame('too long'), status: 'failed', error: 30002 }),
    },
  });
  render(<LocalSends id="9" peerId="2" />, { wrapper: Wrapper });
  expect(screen.getByText('are you there')).toBeVisible();
  expect(screen.getByText('too long')).toBeVisible();
  const rejected = screen.getAllByRole('button', { name: /Message rejected/ });
  fireEvent.click(rejected[0]);
  expect(screen.getAllByRole('note')[0]).toHaveTextContent('The users are not friends.');
  fireEvent.click(screen.getByRole('button', { name: 'Send friend request' }));
  expect(request).toHaveBeenCalledWith('/api/v1/friend-requests', {
    method: 'POST',
    body: { targetId: '2', message: "I'm Alice", remark: '' },
  });
  expect(await screen.findByText('Friend request sent')).toBeVisible();
  // A message the peer cannot accept again only offers deletion.
  fireEvent.click(rejected[1]);
  expect(screen.queryByRole('button', { name: 'Resend' })).toBeNull();
  const deletes = screen.getAllByRole('button', { name: 'Delete' });
  fireEvent.click(deletes[deletes.length - 1]);
  expect(discard).toHaveBeenCalledWith('too long');
});
it('shows the local bubble at once, the spinner after a second and resends on demand', async () => {
  vi.useFakeTimers();
  const { runtime, Wrapper } = testProviders();
  const resend = vi.spyOn(runtime.chat, 'resend');
  // The controller keys its intents by the clientRequestId.
  runtime.chat.store.setState({
    intents: {
      'on my way': intent({ frame: frame('on my way') }),
      'did it arrive': intent({
        frame: frame('did it arrive'),
        status: 'unconfirmed',
        createdAt: Date.now() - 5000,
      }),
      placed: placedIntent(),
    },
  });
  render(
    <>
      <LocalSends id="9" peerId="2" />
      {/* A receipt places the bubble by seq inside the timeline; it shows without status controls. */}
      <LocalSend intent={placedIntent()} />
    </>,
    { wrapper: Wrapper },
  );
  expect(screen.getByText('on my way')).toBeVisible();
  expect(screen.getByText('did it arrive')).toBeVisible();
  expect(screen.getByText('placed')).toBeVisible();
  expect(screen.queryByRole('status')).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Sending result is unconfirmed' }));
  fireEvent.click(screen.getByRole('button', { name: 'Resend' }));
  expect(resend).toHaveBeenCalledWith('did it arrive');
  // The spinner appears after the first second, and never on the placed receipt.
  await act(async () => {
    await vi.advanceTimersByTimeAsync(1000);
  });
  expect(screen.getAllByRole('status')).toHaveLength(2);
});
it('renders only the sends of one conversation without their placed receipts', () => {
  const { runtime, Wrapper } = testProviders();
  runtime.chat.store.setState({
    intents: {
      here: intent({ frame: frame('here') }),
      elsewhere: intent({ frame: frame('elsewhere', '8') }),
      placed2: placedIntent(),
    },
  });
  render(<LocalSends id="9" peerId="2" />, { wrapper: Wrapper });
  expect(screen.getByText('here')).toBeVisible();
  expect(screen.queryByText('elsewhere')).toBeNull();
  expect(screen.queryByText('placed')).toBeNull();
});
