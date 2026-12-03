import styles from './ChatPage.module.css';
import { AiTag } from '../../shared/ui/AiTag';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { intervals } from '../../shared/intervals';
import { useEffect, useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { useStore } from 'zustand';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import {
  useProfile,
  useRememberProfiles,
  useResource,
  usePagedResource,
} from '../../shared/resource';
import type { Conversation } from '../../shared/protocol/common';
import type {
  ConversationsListData,
  ConversationsMembersData,
  PresenceQueryData,
} from '../../shared/protocol/http';
import { Failure } from '../../shared/ui/Feedback';
import { shortTime } from '../../shared/time';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { useDisplayName } from '../../shared/displayName';
import { CreateGroup } from './CreateGroup';
import { ConversationDetails } from './ConversationDetails';
import { Timeline } from './Timeline';
import { Composer } from './Composer';
import { AgentRoom } from './AgentRoom';
import { conversationName, lastMessagePreview } from './model';
import { SystemNotifications } from './SystemNotifications';
import { Icon } from '../../shared/ui/Icon';
import { PaneResizer } from '../../shared/ui/PaneResizer';
import { SearchMessages } from './SearchMessages';
import { MessageInteractions } from './MessageInteractions';
import { useQuery } from '@tanstack/react-query';

function matchesConversation(
  conversation: ConversationsListData['items'][number],
  needle: string,
  fallback: string,
  displayName: string,
) {
  if (!needle) return true;
  return [
    displayName,
    conversationName(conversation, fallback),
    conversation.peer?.nickname,
    conversation.peer?.remark,
    conversation.peer?.id,
  ].some((value) => value?.toLowerCase().includes(needle));
}

function ConversationRow({
  conversation,
  to,
  selected,
  asAgent,
  onSelect,
}: {
  conversation: ConversationsListData['items'][number];
  to: string;
  selected: boolean;
  asAgent?: string;
  onSelect?: () => void;
}) {
  const { t, i18n } = useTranslation();
  const runtime = useRuntime();
  const zone = useStore(runtime.ui, (state) => state.displayTimeZone);
  const self = useStore(runtime.scope.store, (state) => state.user);
  // The list's peer carries no avatar; the store has it when any member or friend list did.
  const peer = useProfile(conversation.peer?.id);
  const last = conversation.lastMessage;
  // Group previews name the sender when the store already knows them.
  const lastSender = useProfile(
    conversation.kind === 'group' && last?.kind === 'user' && last.status === 'normal'
      ? (last.senderId ?? undefined)
      : undefined,
  );
  const nameOf = useDisplayName(asAgent);
  const title =
    conversation.kind === 'direct' && conversation.peer
      ? nameOf(conversation.peer)
      : conversationName(conversation, t('chat.system'));
  return (
    <Link to={to} className={cx(styles.chatRow, selected ? 'active' : '')} onClick={onSelect}>
      {conversation.kind === 'system' ? (
        <IdentityAvatar kind="system" nickname={t('chat.system')} />
      ) : conversation.kind === 'direct' && conversation.peer ? (
        <IdentityAvatar
          nickname={title}
          avatarUrl={peer?.avatarUrl}
          type={conversation.peer.type}
        />
      ) : (
        <IdentityAvatar kind="group" nickname={title} />
      )}
      <span className={styles.chatCopy}>
        <span className={styles.chatTitle}>
          <span>{title}</span>
          {conversation.peer?.type === 'agent' && <AiTag />}
          {conversation.peer?.status && (
            <span className="account-tag">{t(`account.${conversation.peer.status}`)}</span>
          )}
        </span>
        <small>
          {conversation.hasUnreadMention && conversation.unread > 0 && !selected && (
            <span className={styles.mentionMarker}>{t('[Mentioned you]')}</span>
          )}
          {lastSender &&
            lastSender.id !== self?.id &&
            t('Preview sender', { name: nameOf(lastSender) })}
          {last ? lastMessagePreview(last, t) : '\u00a0'}
        </small>
      </span>
      <span className={styles.chatMeta}>
        {last && <time>{shortTime(last.sentAt, zone, t, i18n.language)}</time>}
        {conversation.unread > 0 && (
          <span className={styles.chatBadge}>
            {conversation.unread > 99 ? '99+' : conversation.unread}
          </span>
        )}
      </span>
    </Link>
  );
}
function Room({ id }: { id: string }) {
  return (
    <MessageInteractions key={id}>
      <RoomContent id={id} />
    </MessageInteractions>
  );
}
function RoomContent({ id }: { id: string }) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const nameOf = useDisplayName();
  const detail = useResource<Conversation>(endpoints.conversations.get(id));
  const members = useResource<ConversationsMembersData>(endpoints.conversations.members(id));
  const users = members.data?.items.map((m) => m.user) ?? [];
  const self = useStore(runtime.scope.store, (state) => state.user);
  const agentCount = users.filter((user) => user.type === 'agent').length;
  // Member profiles are the one full record the room loads; share them with the chat store.
  useRememberProfiles(members.data?.items.map((m) => m.user));
  const connected = useStore(runtime.ui, (state) => state.connection.status === 'ready');
  const presence = useQuery({
    queryKey: [runtime.scope.generation, 'peer-presence', detail.data?.peer?.id],
    enabled: !!detail.data?.peer && connected,
    queryFn: () =>
      runtime.api.request<PresenceQueryData>(endpoints.presenceQuery, {
        method: 'POST',
        body: { userIds: [detail.data!.peer!.id] },
      }),
    refetchInterval: intervals.slowPoll,
  });
  const peerPresence =
    connected && !presence.isError
      ? presence.data?.items.find((item) => item.userId === detail.data?.peer?.id)
      : undefined;
  const roomTitle = !detail.data
    ? t('chat.system')
    : detail.data.kind === 'direct' && detail.data.peer
      ? nameOf(detail.data.peer)
      : conversationName(detail.data, t('chat.system'));
  useEffect(() => {
    void runtime.chat.activate(id);
    return () => runtime.chat.leave(id);
  }, [id, runtime]);
  return (
    <section className="room">
      <header
        className={cx('room-header', detail.data?.kind === 'system' ? styles.systemRoomHeader : '')}
      >
        <Link className="mobile-back-inline" to="/chat">
          ←
        </Link>
        <div className="room-title">
          <h2>
            {detail.data?.kind === 'direct' && (
              <span
                className={cx(
                  styles.presenceDot,
                  peerPresence ? (peerPresence.online ? 'online' : 'offline') : 'unknown',
                )}
                role="img"
                aria-label={t(
                  peerPresence
                    ? peerPresence.online
                      ? 'Online'
                      : 'Offline'
                    : 'Status unavailable',
                )}
                title={t(
                  peerPresence
                    ? peerPresence.online
                      ? 'Online'
                      : 'Offline'
                    : 'Status unavailable',
                )}
              />
            )}
            {detail.data?.kind === 'system' && (
              <Icon name="bell" className={styles.roomSystemIcon} />
            )}
            <span className={styles.roomNameText}>{roomTitle}</span>
            {detail.data?.peer?.type === 'agent' && <AiTag />}
            {detail.data?.peer?.status && (
              <span className="account-tag">{t(`account.${detail.data.peer.status}`)}</span>
            )}
          </h2>
          {detail.data?.kind === 'group' && (
            <small>
              {agentCount
                ? t('{{count}} members, {{agents}} Agents', {
                    count: detail.data.memberCount ?? users.length,
                    agents: agentCount,
                  })
                : t('{{count}} members', { count: detail.data.memberCount ?? 0 })}
            </small>
          )}
        </div>
        {detail.data?.kind === 'group' && users.length > 1 && (
          <div className={styles.memberStack} aria-hidden="true">
            {users
              .filter((user) => user.id !== self?.id)
              .slice(0, 4)
              .map((user) => (
                <IdentityAvatar
                  key={user.id}
                  nickname={user.nickname}
                  avatarUrl={user.avatarUrl}
                  type={user.type}
                />
              ))}
          </div>
        )}
        {detail.data?.kind === 'system' && (
          <span className={styles.roomSort}>{t('Newest first')}</span>
        )}
      </header>
      <Failure error={detail.error ?? members.error} />
      {detail.data && detail.data.kind !== 'system' && members.data && (
        <ConversationDetails
          conversation={detail.data}
          members={members.data.items}
          search={(close, trigger) => (
            <SearchMessages
              id={id}
              name={roomTitle}
              members={users}
              trigger={trigger}
              locate={async (message) => {
                const located = await runtime.chat.locate(id, message.id, message.seq);
                if (located) close();
                return located;
              }}
            />
          )}
        />
      )}
      {detail.data?.kind === 'system' ? (
        <SystemNotifications id={id} />
      ) : (
        <Timeline id={id} group={detail.data?.kind === 'group'} members={users} />
      )}
      {detail.data &&
      detail.data.kind !== 'system' &&
      !['dissolved', 'readOnly'].includes(detail.data.status ?? '') ? (
        <Composer
          key={id}
          id={id}
          group={detail.data.kind === 'group'}
          members={users}
          name={roomTitle}
        />
      ) : (
        detail.data?.kind !== 'system' && (
          <p className={styles.readOnly}>
            {t(
              detail.data?.kind === 'group' && detail.data.status === 'dissolved'
                ? 'Group dissolved history'
                : detail.data?.peer?.status === 'deactivated'
                  ? 'Peer deactivated conversation'
                  : 'Read-only conversation',
            )}
          </p>
        )
      )}
    </section>
  );
}

function AgentPerspectiveChat({ agentId }: { agentId: string }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { conversationId } = useParams();
  const nameOf = useDisplayName(agentId);
  const [filter, setFilter] = useState('');
  // The Agent's perspective gets no realtime events; the list refreshes on a timer.
  const conversations = usePagedResource<ConversationsListData['items'][number]>(
    endpoints.conversations.list({ asAgent: agentId, limit: 50 }),
    intervals.agentView,
  );
  const needle = filter.trim().toLowerCase();
  const items = (conversations.data?.items ?? []).filter((conversation) =>
    matchesConversation(
      conversation,
      needle,
      t('chat.system'),
      conversation.kind === 'direct' && conversation.peer
        ? nameOf(conversation.peer)
        : conversationName(conversation, t('chat.system')),
    ),
  );
  return (
    <div className={cx(styles.chatLayout, conversationId ? 'conversation-open' : '')}>
      <section className={styles.conversationList}>
        <div className={styles.conversationHeading}>
          <h1>{t('nav.chat')}</h1>
        </div>
        <div className={styles.conversationToolbar}>
          <label className={styles.conversationSearch}>
            <Icon name="search" />
            <input
              type="text"
              value={filter}
              placeholder={t('Search recipients')}
              aria-label={t('Search recipients')}
              onChange={(event) => setFilter(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Escape' && filter) setFilter('');
                else if (event.key === 'Enter' && needle && items[0]) {
                  void navigate(`/chat/${items[0].id}?asAgent=${encodeURIComponent(agentId)}`);
                  setFilter('');
                }
              }}
            />
            {filter && (
              <button
                type="button"
                className={styles.searchClear}
                aria-label={t('Clear search')}
                onClick={() => setFilter('')}
              >
                <Icon name="close" />
              </button>
            )}
          </label>
          <button
            type="button"
            className={styles.toolbarIconButton}
            aria-label={t('Refresh')}
            data-tooltip={t('Refresh')}
            disabled={conversations.isFetching}
            onClick={() => void conversations.refetch()}
          >
            ⟳
          </button>
        </div>
        <Failure error={conversations.error} />
        {items.map((conversation) => (
          <ConversationRow
            key={conversation.id}
            conversation={conversation}
            to={`/chat/${conversation.id}?asAgent=${encodeURIComponent(agentId)}`}
            selected={conversation.id === conversationId}
            asAgent={agentId}
            onSelect={filter ? () => setFilter('') : undefined}
          />
        ))}
        {conversations.hasNextPage && (
          <button
            disabled={conversations.isFetchingNextPage}
            onClick={() => void conversations.fetchNextPage()}
          >
            {t('chat.loadMore')}
          </button>
        )}
        {!conversations.isLoading && !conversations.isError && !items.length && (
          <p className="empty-state">{t(needle ? 'No matching chats' : 'chat.empty')}</p>
        )}
      </section>
      <PaneResizer />
      {conversationId ? (
        <AgentRoom key={conversationId} id={conversationId} agentId={agentId} />
      ) : (
        <section className={styles.conversationPlaceholder}>
          <h2>{t('Choose a conversation')}</h2>
          <p>{t('Agent view welcome')}</p>
        </section>
      )}
    </div>
  );
}
export default function ChatPage() {
  const { conversationId } = useParams();
  const [params] = useSearchParams();
  const asAgent = params.get('asAgent');
  const { t } = useTranslation();
  const runtime = useRuntime();
  const navigate = useNavigate();
  const nameOf = useDisplayName();
  const { conversations, listError } = useStore(runtime.chat.store);
  const [filter, setFilter] = useState('');
  if (asAgent) return <AgentPerspectiveChat key={asAgent} agentId={asAgent} />;
  const needle = filter.trim().toLowerCase();
  const items = conversations.items.filter((conversation) =>
    matchesConversation(
      conversation,
      needle,
      t('chat.system'),
      conversation.kind === 'direct' && conversation.peer
        ? nameOf(conversation.peer)
        : conversationName(conversation, t('chat.system')),
    ),
  );
  return (
    <div className={cx(styles.chatLayout, conversationId ? 'conversation-open' : '')}>
      <section className={styles.conversationList}>
        <div className={styles.conversationHeading}>
          <h1>{t('nav.chat')}</h1>
        </div>
        <div className={styles.conversationToolbar}>
          <label className={styles.conversationSearch}>
            <Icon name="search" />
            <input
              type="text"
              value={filter}
              placeholder={t('Search recipients')}
              aria-label={t('Search recipients')}
              onChange={(event) => setFilter(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Escape' && filter) setFilter('');
                else if (event.key === 'Enter' && needle && items[0]) {
                  void navigate(`/chat/${items[0].id}`);
                  setFilter('');
                }
              }}
            />
            {filter && (
              <button
                type="button"
                className={styles.searchClear}
                aria-label={t('Clear search')}
                onClick={() => setFilter('')}
              >
                <Icon name="close" />
              </button>
            )}
          </label>
          <div className={styles.newConversation}>
            <CreateGroup
              trigger={(open, toggle, openForm) => (
                <>
                  <button
                    type="button"
                    className={styles.newTrigger}
                    aria-label={t('Create')}
                    aria-expanded={open}
                    onClick={toggle}
                  >
                    <Icon name="plus" />
                  </button>
                  {open && (
                    <div className={cx(styles.newMenu, styles.actionMenu)} role="menu">
                      <button role="menuitem" onClick={() => void navigate('/contacts?search=1')}>
                        <Icon name="user-plus" />
                        {t('Add friend')}
                      </button>
                      <button role="menuitem" onClick={openForm}>
                        <Icon name="users" />
                        {t('Create group')}
                      </button>
                      <Link role="menuitem" to="/agents" onClick={toggle}>
                        <Icon name="plug" />
                        {t('Connect an Agent')}
                      </Link>
                    </div>
                  )}
                </>
              )}
            />
          </div>
        </div>
        <Failure
          error={listError}
          retry={() => {
            void runtime.chat.list().catch(() => {});
          }}
        />
        {items.map((c) => (
          <ConversationRow
            key={c.id}
            conversation={c}
            to={`/chat/${c.id}`}
            selected={c.id === conversationId}
            onSelect={filter ? () => setFilter('') : undefined}
          />
        ))}
        {items.length === 0 && (
          <p className="empty-state">{t(needle ? 'No matching chats' : 'chat.empty')}</p>
        )}
        {conversations.nextCursor && (
          <button
            onClick={() => {
              void runtime.chat.list(true).catch(() => {});
            }}
          >
            {t('Load more conversations')}
          </button>
        )}
      </section>
      <PaneResizer />
      {conversationId ? (
        <Room key={conversationId} id={conversationId} />
      ) : (
        <section className={cx(styles.conversationPlaceholder, styles.welcomePlaceholder)}>
          <span className={styles.welcomeIcon} aria-hidden="true">
            <Icon name="messages" />
          </span>
          <h2>{t('Choose a conversation')}</h2>
          <p>{t('chat.emptyHint')}</p>
          <div className={styles.welcomeActions}>
            <CreateGroup
              trigger={(_open, _toggle, openForm) => (
                <button type="button" className={styles.lineButton} onClick={openForm}>
                  <Icon name="users" />
                  {t('Create group')}
                </button>
              )}
            />
            <Link className={styles.primaryButton} to="/agents">
              <Icon name="agents" />
              {t('Connect an Agent')}
            </Link>
          </div>
        </section>
      )}
    </div>
  );
}
