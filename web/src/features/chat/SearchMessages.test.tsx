import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { setLanguage } from '../../shared/i18n';
import { testProviders } from '../../test/providers';
import { alice, withFriends } from '../../test/fixtures';
import { SearchMessages } from './SearchMessages';
import type { Message } from '../../shared/protocol/common';
beforeEach(async () => {
  await setLanguage('en');
});
const message: Message = {
  id: '10',
  conversationId: '4',
  seq: '2',
  kind: 'user',
  status: 'normal',
  sender: { id: '1', type: 'human' },
  sentAt: '2026-11-09 01:00:00',
  messageVersion: 1,
  content: {
    format: 'markdown',
    text: 'Find this <script> literal',
    mentions: [],
    attachments: [],
  },
};
it('keeps search scoped to the conversation and appends deduplicated pages safely', async () => {
  const { runtime, Wrapper } = testProviders();
  const user = userEvent.setup();
  const search = vi
    .fn()
    .mockResolvedValueOnce({ items: [message], nextCursor: 'page2' })
    .mockResolvedValueOnce({
      items: [message, { ...message, id: '11', seq: '1' }],
      nextCursor: null,
    });
  vi.spyOn(runtime.api, 'request').mockImplementation(withFriends(search));
  render(<SearchMessages id="4" name="Project" members={[alice]} asAgent="2" locate={vi.fn()} />, {
    wrapper: Wrapper,
  });
  await user.click(screen.getByRole('button', { name: 'Search messages' }));
  await user.type(screen.getByRole('textbox', { name: 'Search messages' }), '<script>');
  await user.click(screen.getByRole('button', { name: 'Search' }));
  expect(await screen.findByText('Loaded 1 results')).toBeVisible();
  expect(search.mock.calls[0][0]).toContain('conversationId=4');
  expect(search.mock.calls[0][0]).toContain('asAgent=2');
  expect(screen.getByRole('dialog').querySelector('script')).toBeNull();
  await user.click(screen.getByRole('button', { name: 'Load more' }));
  expect(await screen.findByText('Loaded 2 results')).toBeVisible();
});
it('uses server context lookup for a search hit and preserves the query when reopened', async () => {
  const { runtime, Wrapper } = testProviders();
  const user = userEvent.setup();
  vi.spyOn(runtime.api, 'request').mockImplementation(
    withFriends(async () => ({ items: [message], nextCursor: null })),
  );
  const locate = vi.fn().mockResolvedValue(true);
  render(<SearchMessages id="4" name="Project" members={[alice]} locate={locate} />, {
    wrapper: Wrapper,
  });
  await user.click(screen.getByRole('button', { name: 'Search messages' }));
  await user.type(screen.getByRole('textbox'), 'Find');
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Search' }));
  await user.click(await screen.findByRole('button', { name: /Alice.*Find this/ }));
  expect(locate).toHaveBeenCalledWith(message);
  await user.click(screen.getByRole('button', { name: 'Search messages' }));
  expect(screen.getByRole('textbox')).toHaveValue('Find');
});
