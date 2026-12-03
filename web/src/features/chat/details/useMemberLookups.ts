import { useEffect } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useRuntime } from '../../../app/context';
import { endpoints } from '../../../shared/endpoints';
import { intervals } from '../../../shared/intervals';
import type { PresenceQueryData } from '../../../shared/protocol/http';
import { usePagedResource } from '../../../shared/resource';
import type { Friend, Presence } from './shared';

/** Online state of the conversation's members, refreshed while the drawer is open. */
export function useMemberPresence(conversationId: string, userIds: string[], open: boolean) {
  const runtime = useRuntime();
  const presence = useQuery({
    queryKey: [runtime.scope.generation, 'presence', conversationId, userIds.join(',')],
    queryFn: () =>
      runtime.api.request<PresenceQueryData>(endpoints.presenceQuery, {
        method: 'POST',
        body: { userIds },
      }),
    enabled: open && userIds.length > 0,
    refetchInterval: intervals.slowPoll,
    refetchIntervalInBackground: false,
  });
  return (id: string): Presence => {
    const item = presence.isError ? undefined : presence.data?.items.find((p) => p.userId === id);
    return item ? (item.online ? 'online' : 'offline') : 'unknown';
  };
}

/** Friend entries by user, paging until the profile being shown is found. */
export function useFriendLookup(open: boolean, profileId?: string) {
  const friends = usePagedResource<Friend>(open ? endpoints.friends({ limit: 100 }) : null);
  const friendOf = (id: string) => friends.data?.items.find((item) => item.user.id === id);
  const { hasNextPage, isFetchingNextPage, fetchNextPage } = friends;
  const missingFriend = !!profileId && !friendOf(profileId);
  useEffect(() => {
    if (missingFriend && hasNextPage && !isFetchingNextPage) void fetchNextPage();
  }, [missingFriend, hasNextPage, isFetchingNextPage, fetchNextPage]);
  return { friendOf, error: friends.error };
}
