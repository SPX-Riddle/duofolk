import { beforeEach, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { Composer } from './Composer';
import { testProviders } from '../../test/providers';
import { setLanguage } from '../../shared/i18n';
import { uploadFile } from './uploads';
import { alice, bob } from '../../test/fixtures';
vi.mock('./uploads', () => ({ uploadFile: vi.fn() }));
beforeEach(async () => {
  await setLanguage('en');
  vi.mocked(uploadFile).mockReset();
});
it('retries only the failed attachment and blocks sending until every file is ready', async () => {
  const { runtime, Wrapper } = testProviders();
  runtime.ui.setState({ connection: { status: 'ready', showReconnecting: false } });
  const send = vi.spyOn(runtime.chat, 'send').mockReturnValue('request');
  vi.mocked(uploadFile)
    .mockResolvedValueOnce('first')
    .mockRejectedValueOnce(new Error('Upload failed'))
    .mockResolvedValueOnce('second');
  render(<Composer id="1" group={false} members={[]} />, { wrapper: Wrapper });
  const files = [new File(['a'], 'first.txt'), new File(['b'], 'second.txt')];
  fireEvent.change(screen.getByLabelText('Attach files', { selector: 'input' }), {
    target: { files },
  });
  await waitFor(() => expect(screen.getByRole('button', { name: 'Retry' })).toBeVisible());
  expect(screen.getByRole('button', { name: 'Send' })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Send' })).toBeEnabled());
  expect(vi.mocked(uploadFile).mock.calls.map((call) => call[2].name)).toEqual([
    'first.txt',
    'second.txt',
    'second.txt',
  ]);
  fireEvent.click(screen.getByRole('button', { name: 'Send' }));
  expect(send).toHaveBeenCalledWith(
    '1',
    expect.objectContaining({ attachmentIds: ['first', 'second'] }),
  );
});
it('inserts emoji at the caret without sending or losing surrounding draft text', () => {
  const { runtime, Wrapper } = testProviders();
  runtime.chat.draft('1', 'hello world');
  render(<Composer id="1" group={false} members={[]} />, { wrapper: Wrapper });
  const field = screen.getByRole('textbox') as HTMLTextAreaElement;
  field.setSelectionRange(5, 5);
  fireEvent.click(screen.getByRole('button', { name: 'Emoji' }));
  fireEvent.click(screen.getAllByText('🙂')[0]);
  expect(runtime.chat.store.getState().drafts['1']).toBe('hello🙂 world');
  expect(runtime.chat.store.getState().intents).toEqual({});
});
it('searches the bundled Unicode emoji set by name', async () => {
  const { runtime, Wrapper } = testProviders();
  render(<Composer id="1" group={false} members={[]} />, { wrapper: Wrapper });
  fireEvent.click(screen.getByRole('button', { name: 'Emoji' }));
  fireEvent.change(screen.getByRole('textbox', { name: 'Search emoji' }), {
    target: { value: 'rocket' },
  });
  fireEvent.click(await screen.findByRole('button', { name: 'rocket' }));
  expect(runtime.chat.store.getState().drafts['1']).toBe('🚀');
});
it('previews a draft image locally and hides the placeholder while an attachment is waiting', async () => {
  const create = vi.fn(() => 'blob:preview');
  const revoke = vi.fn();
  // jsdom has no object URLs; the test supplies and later removes them.
  Object.assign(URL, { createObjectURL: create, revokeObjectURL: revoke });
  vi.mocked(uploadFile).mockReturnValue(new Promise(() => {}));
  const { Wrapper } = testProviders();
  render(<Composer id="1" group={false} members={[]} />, { wrapper: Wrapper });
  const field = screen.getByRole('textbox', { name: 'Message' });
  expect(field).toHaveAttribute('placeholder');
  const image = new File(['png'], 'photo.png', { type: 'image/png' });
  fireEvent.change(screen.getByLabelText('Attach files', { selector: 'input' }), {
    target: { files: [image] },
  });
  expect(await screen.findByRole('img', { name: 'photo.png' })).toHaveAttribute(
    'src',
    'blob:preview',
  );
  expect(create).toHaveBeenCalledWith(image);
  expect(field).not.toHaveAttribute('placeholder');
  fireEvent.click(screen.getByRole('button', { name: 'Cancel photo.png' }));
  expect(revoke).toHaveBeenCalledWith('blob:preview');
  expect(field).toHaveAttribute('placeholder');
  Reflect.deleteProperty(URL, 'createObjectURL');
  Reflect.deleteProperty(URL, 'revokeObjectURL');
});
it('opens mentions on a typed "@", inserts a spaced unit, deletes it whole and sends its ID', async () => {
  const { runtime, Wrapper } = testProviders();
  runtime.ui.setState({ connection: { status: 'ready', showReconnecting: false } });
  const send = vi.spyOn(runtime.chat, 'send').mockReturnValue('request');
  const lin = { ...bob, id: '2', nickname: 'Lin' };
  render(<Composer id="1" group members={[alice, lin]} />, { wrapper: Wrapper });
  const field = screen.getByRole('textbox', { name: 'Message' }) as HTMLTextAreaElement;
  fireEvent.change(field, { target: { value: 'hi', selectionStart: 2, selectionEnd: 2 } });
  fireEvent.change(field, { target: { value: 'hi@', selectionStart: 3, selectionEnd: 3 } });
  expect(screen.getByRole('option', { name: /Lin/ })).toBeVisible();
  expect(screen.queryByRole('option', { name: /Alice/ })).toBeNull();
  fireEvent.click(screen.getByRole('option', { name: /Lin/ }));
  expect(runtime.chat.store.getState().drafts['1']).toBe('hi @Lin ');
  expect(screen.getByText('@Lin', { selector: '.mention' })).toBeInTheDocument();
  field.setSelectionRange(8, 8);
  fireEvent.keyDown(field, { key: 'Backspace' });
  expect(runtime.chat.store.getState().drafts['1']).toBe('hi ');
  fireEvent.change(field, { target: { value: 'hi @', selectionStart: 4, selectionEnd: 4 } });
  fireEvent.keyDown(field, { key: 'Escape' });
  expect(screen.queryByRole('option')).toBeNull();
  expect(runtime.chat.store.getState().drafts['1']).toBe('hi @');
  fireEvent.change(field, { target: { value: 'hi @@', selectionStart: 5, selectionEnd: 5 } });
  fireEvent.keyDown(field, { key: 'ArrowDown' });
  fireEvent.keyDown(field, { key: 'Enter' });
  expect(runtime.chat.store.getState().drafts['1']).toBe('hi @ @Lin ');
  fireEvent.click(screen.getByRole('button', { name: 'Send' }));
  expect(send).toHaveBeenCalledWith('1', expect.objectContaining({ mentions: ['2'] }));
});
it('lists members by remark but mentions them by nickname', async () => {
  const { runtime, Wrapper } = testProviders();
  const lin = { ...bob, id: '2', nickname: 'Lin' };
  vi.spyOn(runtime.api, 'request').mockResolvedValue({
    items: [{ user: lin, remark: 'Colleague' }],
    nextCursor: null,
  });
  render(<Composer id="1" group members={[alice, lin]} />, { wrapper: Wrapper });
  const field = screen.getByRole('textbox', { name: 'Message' }) as HTMLTextAreaElement;
  fireEvent.change(field, { target: { value: '@', selectionStart: 1, selectionEnd: 1 } });
  fireEvent.click(await screen.findByRole('option', { name: /Colleague/ }));
  expect(runtime.chat.store.getState().drafts['1']).toBe('@Lin ');
});
