import { isInaccessible } from './api';
import { useInfiniteQuery, useQuery, type QueryClient } from '@tanstack/react-query';
import { useEffect } from 'react';
import { useStore } from 'zustand';
import { useRuntime } from '../app/context';
import type { Profile } from './protocol/common';
export function useResource<T>(path: string | null, active = true, interval?: number) {
  const { api, scope, queries } = useRuntime();
  return useQuery({
    queryKey: [scope.generation, path],
    enabled: path !== null,
    refetchInterval: interval,
    refetchIntervalInBackground: false,
    queryFn: async ({ signal }) => {
      const key = [scope.generation, path];
      try {
        return await api.request<T>(path!, {
          signal,
          active: active && !queries.getQueryState(key)?.dataUpdatedAt,
        });
      } catch (error) {
        if (isInaccessible(error)) queries.setQueryData(key, null);
        throw error;
      }
    },
  });
}

export function usePagedResource<T>(path: string | null, interval?: number) {
  const { api, scope } = useRuntime();
  const result = useInfiniteQuery({
    queryKey: [scope.generation, 'paged', path],
    enabled: path !== null,
    refetchInterval: interval,
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam, signal }) =>
      api.request<{ items: T[]; nextCursor?: string | null }>(
        path! +
          (pageParam
            ? `${path!.includes('?') ? '&' : '?'}cursor=${encodeURIComponent(pageParam)}`
            : ''),
        { signal, active: true },
      ),
    getNextPageParam: (page) => page?.nextCursor ?? undefined,
  });
  return {
    ...result,
    data:
      result.isError || !result.data
        ? undefined
        : {
            items: result.data.pages.flatMap((page) => page?.items ?? []),
            nextCursor: result.data.pages.at(-1)?.nextCursor,
          },
  };
}

/** What the page already knows about a user from its lists and events; it never requests. */
export function useProfile(id: string | undefined): Profile | undefined {
  const { chat } = useRuntime();
  return useStore(chat.store, (state) => (id ? state.profiles[id] : undefined));
}

/** Feeds the profiles a page loaded over HTTP (such as a member list) to the chat store once. */
export function useRememberProfiles(profiles: (Partial<Profile> | undefined)[] | undefined) {
  const { chat } = useRuntime();
  const key = profiles?.map((profile) => profile?.id).join(',');
  useEffect(() => {
    if (profiles) chat.remember(...profiles);
    // Only the set of users matters; their fields are merged on arrival.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [chat, key]);
}

/**
 * Marks the queries of the current session whose path starts with one of the given endpoint
 * prefixes as stale. Every query key carries its path, so a prefix covers every parameter
 * variant of that endpoint; nothing else is refetched. Never invalidate without a key.
 */
export function invalidatePaths(
  queries: QueryClient,
  generation: number,
  ...prefixes: string[]
): Promise<void> {
  return queries.invalidateQueries({
    queryKey: [generation],
    predicate: (query) => {
      const path = query.queryKey.find((part) => typeof part === 'string' && part.startsWith('/'));
      return typeof path === 'string' && prefixes.some((prefix) => path.startsWith(prefix));
    },
  });
}
