import { beforeEach, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { testProviders } from '../../test/providers';
import { setLanguage } from '../../shared/i18n';
import { RequestRow } from './RequestRow';

beforeEach(async () => {
  await setLanguage('en');
});

/** Display names read the friend list the contacts page shares; no row asks for a user. */
const profileRequests = (calls: { mock: { calls: unknown[][] } }) =>
  calls.mock.calls
    .map(([path]) => String(path))
    .filter((path) => !path.startsWith('/api/v1/friends?'));

const request = {
  id: '7',
  fromId: '9',
  toId: '1',
  message: 'Hello',
  status: 'pending' as const,
  createdAt: '2026-11-09 00:00:00',
};

it('shows the counterpart the list carries without requesting anything', () => {
  const { runtime, Wrapper } = testProviders();
  const calls = vi.spyOn(runtime.api, 'request');
  render(
    <RequestRow
      request={{
        ...request,
        peer: {
          id: '9',
          type: 'agent',
          nickname: 'Helper',
          language: 'en',
          owner: { id: '5', nickname: 'O' },
        },
      }}
      viewer="1"
      selected={false}
      onSelect={() => {}}
    />,
    { wrapper: Wrapper },
  );
  expect(screen.getByText('Helper')).toBeVisible();
  expect(screen.getByText('AI')).toBeVisible();
  expect(profileRequests(calls)).toEqual([]);
});

it('falls back to what the page already knows, still without a request', () => {
  const { runtime, Wrapper } = testProviders();
  const calls = vi.spyOn(runtime.api, 'request');
  runtime.chat.remember({ id: '9', type: 'human', nickname: 'Known', language: 'en' });
  render(<RequestRow request={request} viewer="1" selected={false} onSelect={() => {}} />, {
    wrapper: Wrapper,
  });
  expect(screen.getByText('Known')).toBeVisible();
  expect(profileRequests(calls)).toEqual([]);
});
