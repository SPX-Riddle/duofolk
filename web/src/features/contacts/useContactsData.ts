import { endpoints } from '../../shared/endpoints';
import { useMemo } from 'react';
import { usePagedResource, useRememberProfiles } from '../../shared/resource';
import type { ConversationsListData } from '../../shared/protocol/http';
import { type Friend } from './ContactProfile';

import type { Request } from './contactsTypes';

const collator = new Intl.Collator(['zh-Hans-u-co-pinyin', 'en'], { sensitivity: 'base' });
const displayName = ({ user, remark }: Friend) => remark || user.nickname;
type Group = ConversationsListData['items'][number];

/** Friends, friend requests and groups of the contacts page, filtered by the search text. */
export function useContactsData({
  agentId,
  viewer,
  filter,
  withGroups,
}: {
  agentId?: string;
  viewer?: string;
  filter: string;
  /** Groups are only loaded once their section is open or one is selected. */
  withGroups: boolean;
}) {
  const base = endpoints.actingBase(agentId);
  const friends = usePagedResource<Friend>(endpoints.friends({ limit: 100 }, base));
  // Friends are full profiles; share them so avatars elsewhere need no request.
  useRememberProfiles(friends.data?.items.map((item) => item.user));
  const requests = usePagedResource<Request>(
    endpoints.friendRequests({ box: 'all', status: 'all', limit: 100 }, base),
  );
  // Each request carries its counterpart, who is often not a friend; share them like friends.
  useRememberProfiles(requests.data?.items.map((item) => item.peer));
  const groups = usePagedResource<Group>(
    withGroups ? endpoints.conversations.list({ asAgent: agentId, limit: 100 }) : null,
  );
  const needle = filter.trim().toLowerCase();
  const contacts = useMemo(
    () =>
      (friends.data?.items ?? [])
        .filter((item) =>
          `${item.remark ?? ''} ${item.user.nickname} ${item.user.id}`
            .toLowerCase()
            .includes(needle),
        )
        .sort((a, b) => collator.compare(displayName(a), displayName(b))),
    [friends.data, needle],
  );
  const groupItems = (groups.data?.items ?? []).filter(
    (group) => group.kind === 'group' && (group.name ?? '').toLowerCase().includes(needle),
  );
  const pendingCount =
    requests.data?.items.filter((item) => item.status === 'pending' && item.toId === viewer)
      .length ?? 0;
  const friendIds = useMemo(
    () => new Set((friends.data?.items ?? []).map((item) => item.user.id)),
    [friends.data],
  );
  const friendOf = (userId: string) => friends.data?.items.find((item) => item.user.id === userId);
  return {
    base,
    needle,
    friends,
    requests,
    groups,
    contacts,
    groupItems,
    pendingCount,
    friendIds,
    friendOf,
  };
}
