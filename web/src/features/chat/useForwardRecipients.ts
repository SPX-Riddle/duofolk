import { endpoints } from '../../shared/endpoints';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import type {
  FriendsListData,
  ConversationsListData,
  ConversationsMembersData,
} from '../../shared/protocol/http';
import { usePagedResource, useRememberProfiles, useResource } from '../../shared/resource';
import { conversationName, userContent } from './model';
import { useDisplayName } from '../../shared/displayName';

import type { ForwardTarget, Recipient } from './forwardTypes';

/** The people and chats a forwarded message can go to, filtered by the search text, and a preview of what is sent. */
export function useForwardRecipients(source: ForwardTarget, search: string) {
  const { t } = useTranslation();
  const nameOf = useDisplayName();
  const runtime = useRuntime();
  const friends = usePagedResource<FriendsListData['items'][number]>(
    endpoints.friends({ limit: 100 }),
  );
  useRememberProfiles(friends.data?.items.map((item) => item.user));
  const groups = usePagedResource<ConversationsListData['items'][number]>(
    endpoints.conversations.list({ limit: 100 }),
  );
  const sourceRoom = useStore(runtime.chat.store, (state) => state.rooms[source.conversationId]);
  const members = useResource<ConversationsMembersData>(
    endpoints.conversations.members(source.conversationId),
  );
  const origin = groups.data?.items.find((item) => item.id === source.conversationId);
  const friendIds = new Set((friends.data?.items ?? []).map((item) => item.user.id));
  const needle = search.trim().toLocaleLowerCase();
  // Recent chats first, then friends without a chat yet; never the chat being forwarded from.
  const recent: Recipient[] = (groups.data?.items ?? [])
    .filter((item) => item.id !== source.conversationId)
    .filter((item) =>
      item.kind === 'group'
        ? !['dissolved', 'readOnly'].includes(item.status ?? '')
        : item.kind === 'direct' && !!item.peer && friendIds.has(item.peer.id),
    )
    .map((item) => ({
      key: item.kind === 'group' ? `group:${item.id}` : `peer:${item.peer!.id}`,
      conversation: item.id,
      peer: item.peer?.id,
      name:
        item.kind === 'direct' && item.peer
          ? nameOf(item.peer)
          : conversationName(item, t('Group')),
      agent: item.peer?.type === 'agent',
      group: item.kind === 'group',
    }));
  const known = new Set(recent.map((item) => item.key));
  const candidates: Recipient[] = [
    ...recent,
    ...(friends.data?.items ?? [])
      .filter((item) => !item.user.status || item.user.status === 'active')
      .filter((item) => !known.has(`peer:${item.user.id}`))
      .filter((item) => origin?.kind !== 'direct' || origin.peer?.id !== item.user.id)
      .map((item) => ({
        key: `peer:${item.user.id}`,
        peer: item.user.id,
        name: item.remark || item.user.nickname,
        agent: item.user.type === 'agent',
      })),
  ].filter((item) => item.name.toLocaleLowerCase().includes(needle));
  const preview = source.messageIds
    .map((id) => sourceRoom?.messages[id])
    .filter((message) => !!message)
    .map((message) => {
      const sender = members.data?.items.find((member) => member.user.id === message.sender?.id);
      return {
        id: message.id,
        sender: sender ? nameOf(sender.user) : '',
        text: userContent(message)?.text || t('Attachments'),
      };
    });
  return { friends, groups, candidates, preview };
}
