import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { it, expect, vi } from 'vitest';
import { AttachmentView } from './AttachmentView';
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (s: string) => s }) }));
it('renews expired signed URLs before downloading, and does not render HTML as an image', async () => {
  const attachment = {
    id: '1',
    name: 'page.html',
    mimeType: 'text/html',
    size: 4,
    status: 'available' as const,
    purpose: 'normal' as const,
    url: 'https://example.org/expired',
    expiresAt: '2000-01-01 00:00:00',
  };
  const refresh = vi.fn().mockResolvedValue({
    ...attachment,
    url: 'https://example.org/renewed',
    expiresAt: '2099-01-01 00:00:00',
  });
  let clicked = '';
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
    this: HTMLAnchorElement,
  ) {
    clicked = this.href;
  });
  const view = render(<AttachmentView attachment={attachment} refresh={refresh} />);
  expect(view.container.querySelector('img,iframe')).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Download' }));
  await waitFor(() => expect(clicked).toBe('https://example.org/renewed'));
  expect(refresh).toHaveBeenCalledOnce();
});
it('shows an expired attachment without a download action', () => {
  render(
    <AttachmentView
      attachment={{
        id: '1',
        name: 'old.png',
        mimeType: 'image/png',
        size: 4,
        status: 'expired',
        purpose: 'normal',
      }}
      refresh={vi.fn()}
    />,
  );
  expect(screen.getByText('Expired')).toBeVisible();
  expect(screen.queryByRole('button', { name: 'Download' })).toBeNull();
});
it('shows an image as the picture itself and enlarges it on click', async () => {
  const view = render(
    <AttachmentView
      attachment={{
        id: '2',
        name: 'image.png',
        mimeType: 'image/png',
        size: 2048,
        status: 'available',
        purpose: 'normal',
        url: 'https://example.org/photo',
        expiresAt: '2099-01-01 00:00:00',
      }}
      refresh={vi.fn()}
    />,
  );
  // The picture is the content; a pasted image's generic browser name is not shown, the size is.
  expect(view.container.querySelector('.file-card')).toBeNull();
  expect(view.container.querySelector('button img')).toHaveAttribute(
    'src',
    'https://example.org/photo',
  );
  expect(screen.queryByText('image.png')).toBeNull();
  expect(screen.getByText('2.0 KB')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Download' })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Preview image image.png' }));
  const dialog = await screen.findByRole('dialog');
  expect(dialog.querySelector('img')).toHaveAttribute('src', 'https://example.org/photo');
  expect(screen.getByRole('button', { name: 'Download' })).toBeVisible();
});
it('falls back to a file card when a renewed image still fails to load', async () => {
  const attachment = {
    id: '3',
    name: 'scan.png',
    mimeType: 'image/png',
    size: 2048,
    status: 'available' as const,
    purpose: 'normal' as const,
    url: 'https://example.org/broken',
    expiresAt: '2099-01-01 00:00:00',
  };
  const refresh = vi.fn().mockResolvedValue({ ...attachment, url: 'https://example.org/again' });
  const view = render(<AttachmentView attachment={attachment} refresh={refresh} />);
  fireEvent.error(view.container.querySelector('img')!);
  await waitFor(() =>
    expect(view.container.querySelector('img')).toHaveAttribute('src', 'https://example.org/again'),
  );
  fireEvent.error(view.container.querySelector('img')!);
  expect(view.container.querySelector('.file-card')).not.toBeNull();
  expect(screen.getByRole('button', { name: 'Download' })).toBeVisible();
  expect(refresh).toHaveBeenCalledOnce();
});
