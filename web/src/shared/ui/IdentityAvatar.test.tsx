import { expect, it, vi } from 'vitest';
import { render, waitFor } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { createRuntime } from '../../app/runtime';
import { RuntimeContext } from '../../app/context';
import { IdentityAvatar } from './IdentityAvatar';
import { endpoints } from '../endpoints';
import { invalidatePaths, useResource } from '../resource';
import { setLanguage } from '../i18n';

it('renders uploaded and default avatars from props without requesting a profile', async () => {
  const runtime = createRuntime();
  const request = vi.spyOn(runtime.api, 'request').mockResolvedValue({ nickname: 'x' });
  const view = render(
    <RuntimeContext.Provider value={runtime}>
      <QueryClientProvider client={runtime.queries}>
        <IdentityAvatar nickname="Ada" avatarUrl="/files/a.png" />
        <IdentityAvatar nickname="Bo" />
        <IdentityAvatar nickname="Me" />
      </QueryClientProvider>
    </RuntimeContext.Provider>,
  );
  expect(view.container.querySelectorAll('img')).toHaveLength(1);
  expect(view.container.querySelector('img')?.getAttribute('src')).toMatch(/\/files\/a\.png$/);
  const humans = view.container.querySelectorAll('[data-avatar-kind="human"]');
  expect(humans).toHaveLength(3);
  expect(view.container.querySelectorAll('[data-avatar-kind="human"] svg')).toHaveLength(2);
  // The old component polled every 30 seconds; nothing may be scheduled now.
  vi.useFakeTimers();
  await vi.advanceTimersByTimeAsync(120000);
  vi.useRealTimers();
  expect(request).not.toHaveBeenCalled();
  expect(runtime.queries.getQueryCache().getAll()).toHaveLength(0);
});

it('uses a robot glyph and the Agent wrapper for uploaded images', () => {
  const view = render(
    <>
      <IdentityAvatar type="agent" nickname="Nova" avatarUrl="/files/nova.png" />
      <IdentityAvatar type="agent" nickname="Orion" />
      <IdentityAvatar kind="group" nickname="Weekend" />
      <IdentityAvatar kind="system" nickname="Notifications" />
    </>,
  );
  const avatars = view.container.querySelectorAll('.avatar');
  expect(avatars[0]).toHaveAttribute('data-avatar-kind', 'agent');
  expect(avatars[0]?.querySelector('img')).toBeInTheDocument();
  expect(avatars[1]).toHaveAttribute('data-avatar-kind', 'agent');
  expect(avatars[1]?.querySelector('svg')).toBeInTheDocument();
  expect(avatars[2]).toHaveAttribute('data-avatar-kind', 'group');
  expect(avatars[3]).toHaveAttribute('data-avatar-kind', 'system');
  expect(avatars[3]?.querySelector('svg')).toBeInTheDocument();
});

it('invalidates only the queries under the given endpoint prefixes', async () => {
  await setLanguage('en');
  const runtime = createRuntime();
  const Wrapper = ({ children }: { children: React.ReactNode }) => (
    <RuntimeContext.Provider value={runtime}>
      <QueryClientProvider client={runtime.queries}>
        <MemoryRouter>{children}</MemoryRouter>
      </QueryClientProvider>
    </RuntimeContext.Provider>
  );
  const paths = {
    friends: endpoints.friends({ limit: 100 }),
    agentFriends: endpoints.friends({ limit: 100 }, endpoints.actingBase('9')),
    requests: endpoints.friendRequests({ box: 'all', status: 'pending', limit: 100 }),
    agents: endpoints.agents.list,
    me: endpoints.me,
  };
  const counts: Record<string, number> = {};
  const request = vi.spyOn(runtime.api, 'request').mockImplementation(async (path) => {
    counts[path] = (counts[path] ?? 0) + 1;
    return { items: [] };
  });
  const Probe = () => {
    useResource(paths.friends, false);
    useResource(paths.agentFriends, false);
    useResource(paths.requests, false);
    useResource(paths.agents, false);
    useResource(paths.me, false);
    return null;
  };
  render(<Probe />, { wrapper: Wrapper });
  await waitFor(() => expect(Object.values(paths).every((path) => counts[path] === 1)).toBe(true));
  await invalidatePaths(runtime.queries, runtime.scope.generation, ...endpoints.friendRoutes('9'));
  await waitFor(() => expect(counts[paths.friends]).toBe(2));
  expect(counts[paths.agentFriends]).toBe(2);
  expect(counts[paths.requests]).toBe(2);
  // Unrelated queries keep their data.
  expect(counts[paths.agents]).toBe(1);
  expect(counts[paths.me]).toBe(1);
  // Five first loads plus the three refetched friend queries.
  expect(request).toHaveBeenCalledTimes(8);
  runtime.queries.clear();
});
