import { beforeEach, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { ProfileEditor } from './ProfileEditor';
import { testProviders } from '../../test/providers';
import { alice } from '../../test/fixtures';
import { setLanguage, i18n } from '../i18n';

beforeEach(async () => {
  await setLanguage('en');
});
it('saves only the edited field once on Enter and keeps another field draft', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = testProviders();
  const request = vi
    .spyOn(runtime.api, 'request')
    .mockResolvedValue({ ...alice, nickname: 'New name' });
  const saved = vi.fn();
  render(
    <ProfileEditor
      profile={{ ...alice, bio: 'Old bio' }}
      email="alice@example.org"
      onSaved={saved}
    />,
    { wrapper: Wrapper },
  );
  // Both fields are always editable inputs; save buttons appear only for a changed field.
  expect(screen.getByRole('textbox', { name: 'Bio' })).toHaveValue('Old bio');
  expect(screen.queryByRole('button', { name: 'Save' })).toBeNull();
  await user.clear(screen.getByRole('textbox', { name: 'Bio' }));
  await user.type(screen.getByRole('textbox', { name: 'Bio' }), 'Unsaved bio');
  expect(screen.getAllByRole('button', { name: 'Save' })).toHaveLength(1);
  await user.clear(screen.getByRole('textbox', { name: 'Display name' }));
  await user.type(screen.getByRole('textbox', { name: 'Display name' }), 'New name{Enter}');
  expect(request).toHaveBeenCalledExactlyOnceWith('/api/v1/me', {
    method: 'PATCH',
    body: { nickname: 'New name' },
  });
  expect(screen.getByRole('textbox', { name: 'Bio' })).toHaveValue('Unsaved bio');
  expect(screen.getByText('alice@example.org')).toBeVisible();
  expect(screen.getByRole('button', { name: 'Copy duofolk ID' })).toBeVisible();
});
it('does not upload a preview until confirmed or change language on save', async () => {
  const user = userEvent.setup();
  const { runtime, Wrapper } = testProviders();
  vi.stubGlobal(
    'URL',
    Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:avatar'), revokeObjectURL: vi.fn() }),
  );
  const request = vi
    .spyOn(runtime.api, 'request')
    .mockResolvedValue({ ...alice, avatarUrl: '/files/avatars/new.jpg', language: 'en' });
  render(<ProfileEditor profile={alice} onSaved={vi.fn()} />, { wrapper: Wrapper });
  const file = new File(['avatar'], 'portrait.png', { type: 'image/png' });
  fireEvent.change(screen.getByLabelText('Avatar', { selector: 'input' }), {
    target: { files: [file] },
  });
  expect(screen.getByRole('dialog')).toBeVisible();
  expect(request).not.toHaveBeenCalled();
  await user.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(request).not.toHaveBeenCalled();
  fireEvent.change(screen.getByLabelText('Avatar', { selector: 'input' }), {
    target: { files: [file] },
  });
  await user.click(screen.getByRole('button', { name: 'Confirm' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(request).toHaveBeenCalledExactlyOnceWith(
    '/api/v1/me/avatar',
    expect.objectContaining({ method: 'PUT', binary: file }),
  );
  expect(i18n.language).toBe('en');
});

it('shows character counts and stops bio edits at 200 characters', () => {
  const { Wrapper } = testProviders();
  render(<ProfileEditor profile={{ ...alice, bio: 'Hello' }} onSaved={vi.fn()} />, {
    wrapper: Wrapper,
  });
  expect(screen.getByText('5/200')).toBeVisible();
  const bio = screen.getByRole('textbox', { name: 'Bio' });
  fireEvent.change(bio, { target: { value: 'a'.repeat(230) } });
  expect(bio).toHaveValue('a'.repeat(200));
  expect(screen.getByText('200/200')).toBeVisible();
});
