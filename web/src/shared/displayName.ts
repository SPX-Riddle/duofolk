import { endpoints } from './endpoints';
import { usePagedResource, useRememberProfiles } from './resource';
import type { FriendsListData } from './protocol/http';

/**
 * Looks up the viewer's friend remark for a user id: returns the remark string (empty string if
 * the friend has no remark), or `undefined` when the user is not in the loaded friend list.
 */
export function useFriendRemark(agentId?: string) {
  // shortcut: only the first 100 friends carry remarks, load later pages when lists grow past that.
  const friends = usePagedResource<FriendsListData['items'][number]>(
    endpoints.friends({ limit: 100 }, endpoints.actingBase(agentId)),
  );
  useRememberProfiles(friends.data?.items.map((item) => item.user));
  return (userId: string) => {
    const friend = friends.data?.items.find((item) => item.user.id === userId);
    return friend ? friend.remark : undefined;
  };
}

/**
 * Names a user as the viewer sees them: their friend remark, else the nickname. Text that is
 * sent to others, such as @mentions, must keep using the nickname.
 */
export function useDisplayName(agentId?: string) {
  const remarkOf = useFriendRemark(agentId);
  return (user: { id: string; nickname: string; remark?: string | null }) => {
    const remark = remarkOf(user.id);
    if (remark !== undefined) return remark || user.nickname;
    return user.remark || user.nickname;
  };
}
