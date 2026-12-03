import styles from './ContactsPage.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { useEffect, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import type { Conversation } from '../../shared/protocol/common';
import { query } from '../../shared/operations';
import { Failure } from '../../shared/ui/Feedback';
import { FriendRequestCard } from './FriendRequestCard';
import { ContactProfile } from './ContactProfile';
import { ContactList } from './ContactList';
import { PaneResizer } from '../../shared/ui/PaneResizer';
import { Icon } from '../../shared/ui/Icon';
import { AddFriend } from './AddFriend';
import { SectionToggle } from './SectionToggle';
import { RequestRow } from './RequestRow';
import { DetailFrame } from './DetailFrame';
import { useContactsData } from './useContactsData';
import { GroupDetail } from './GroupDetail';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';

type Section = 'requests' | 'groups' | 'contacts';
type Selection =
  { kind: 'contact' | 'request' | 'group'; id: string } | { kind: 'find'; query?: string };

export default function ContactsPage({ agentId: propAgentId }: { agentId?: string }) {
  const [params] = useSearchParams();
  const agentId = propAgentId ?? params.get('asAgent') ?? undefined;
  return <ContactsContent key={agentId ?? 'owner'} agentId={agentId} />;
}

function ContactsContent({ agentId }: { agentId?: string }) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const owner = useStore(runtime.scope.store, (state) => state.user);
  const viewer = agentId ?? owner?.id;
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const [error, setError] = useState<unknown>();
  const live = useRef(true);
  useEffect(() => {
    live.current = true;
    return () => {
      live.current = false;
    };
  }, []);
  const [collapsed, setCollapsed] = useState<Record<Section, boolean>>({
    requests: true,
    groups: true,
    contacts: false,
  });
  const [selection, setSelection] = useState<Selection | undefined>(
    params.get('search') === '1' && !agentId
      ? { kind: 'find', query: params.get('q') ?? undefined }
      : undefined,
  );
  const [filter, setFilter] = useState('');
  // The directory scrolls; the contacts list positions its rows against it.
  const directory = useRef<HTMLElement>(null);
  const {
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
  } = useContactsData({
    agentId,
    viewer,
    filter,
    withGroups: !collapsed.groups || selection?.kind === 'group',
  });
  const select = (next?: Selection) => setSelection(next);
  const toggle = (value: Section) =>
    setCollapsed((current) => ({ ...current, [value]: !current[value] }));
  const chat = async (userId: string) => {
    const room = await runtime.api.request<Conversation>(
      endpoints.conversations.direct(userId, { asAgent: agentId }),
      { active: true },
    );
    if (live.current) void navigate(`/chat/${room.id}${query({ asAgent: agentId })}`);
  };
  const selectedFriend =
    selection?.kind === 'contact'
      ? friends.data?.items.find((item) => item.user.id === selection.id)
      : undefined;
  const selectedGroup =
    selection?.kind === 'group'
      ? groups.data?.items.find((group) => group.id === selection.id)
      : undefined;
  const isSelected = (kind: 'contact' | 'request' | 'group', id: string) =>
    selection?.kind === kind && selection.id === id;

  return (
    <main className={cx(styles.contactsPage, styles.cbook, selection ? 'contact-open' : '')}>
      <section ref={directory} className={cx(styles.contactsDirectory, styles.cbookDirectory)}>
        <Failure error={error ?? friends.error ?? requests.error ?? groups.error} />
        <h1 className={styles.cbookTitle}>{t('nav.contacts')}</h1>
        <div className={styles.cbookToolbar}>
          <label className={styles.cbookSearch}>
            <Icon name="search" />
            <input
              value={filter}
              onChange={(event) => setFilter(event.target.value)}
              placeholder={t('Search people')}
              aria-label={t('Search people')}
            />
          </label>
          {!agentId && (
            <button
              type="button"
              className={styles.cbookPlus}
              aria-label={t('Add friend')}
              aria-pressed={selection?.kind === 'find'}
              onClick={() => select({ kind: 'find' })}
            >
              <Icon name="plus" />
            </button>
          )}
        </div>
        <SectionToggle
          open={!collapsed.requests}
          label={t('New friends')}
          count={pendingCount}
          alert
          onToggle={() => toggle('requests')}
        />
        {!collapsed.requests && (
          <div className="cbook-section">
            {requests.data?.items.map((request) => (
              <RequestRow
                key={request.id}
                request={request}
                viewer={viewer}
                agentId={agentId}
                selected={isSelected('request', request.id)}
                onSelect={() => select({ kind: 'request', id: request.id })}
              />
            ))}
            {requests.hasNextPage && (
              <button
                className={styles.cbookMore}
                onClick={() => void requests.fetchNextPage()}
                disabled={requests.isFetchingNextPage}
              >
                {t('chat.loadMore')}
              </button>
            )}
            {requests.data?.items.length === 0 && (
              <p className={styles.cbookEmpty}>{t('No friend requests')}</p>
            )}
          </div>
        )}
        <SectionToggle
          open={!collapsed.groups}
          label={t('Groups')}
          onToggle={() => toggle('groups')}
        />
        {!collapsed.groups && (
          <div className="cbook-section">
            {groupItems.map((group) => (
              <button
                type="button"
                key={group.id}
                className={`cbook-row ${isSelected('group', group.id) ? 'selected' : ''}`}
                onClick={() => select({ kind: 'group', id: group.id })}
              >
                <IdentityAvatar kind="group" nickname={group.name ?? t('Group')} />
                <span className="cbook-row-copy">
                  <span className="cbook-row-name">
                    <span>{group.name ?? t('Group')}</span>
                  </span>
                </span>
              </button>
            ))}
            {groups.hasNextPage && (
              <button
                className={styles.cbookMore}
                onClick={() => void groups.fetchNextPage()}
                disabled={groups.isFetchingNextPage}
              >
                {t('chat.loadMore')}
              </button>
            )}
            {groups.data && groupItems.length === 0 && (
              <p className={styles.cbookEmpty}>{t('No groups yet')}</p>
            )}
          </div>
        )}
        <SectionToggle
          open={!collapsed.contacts}
          label={t('Contacts')}
          count={contacts.length}
          onToggle={() => toggle('contacts')}
        />
        {!collapsed.contacts && (
          <>
            <ContactList
              contacts={contacts}
              scrollElement={directory}
              selected={(id) => isSelected('contact', id)}
              onSelect={(id) => select({ kind: 'contact', id })}
            />
            {friends.hasNextPage && (
              <button
                className={styles.cbookMore}
                onClick={() => void friends.fetchNextPage()}
                disabled={friends.isFetchingNextPage}
              >
                {t('chat.loadMore')}
              </button>
            )}
            {friends.data && contacts.length === 0 && (
              <p className={styles.cbookEmpty}>{t(needle ? 'No results' : 'No contacts yet')}</p>
            )}
          </>
        )}
      </section>
      <PaneResizer />
      <section className={styles.contactDetail}>
        {selection?.kind === 'find' && !agentId ? (
          <AddFriend
            key={selection.query ?? ''}
            initialQuery={selection.query}
            friendIds={friendIds}
            onChat={(person) => void chat(person.id).catch(setError)}
            onOpenRequest={(id) => {
              setCollapsed((current) => ({ ...current, requests: false }));
              select({ kind: 'request', id });
            }}
            onBack={() => select(undefined)}
          />
        ) : selection?.kind === 'request' ? (
          <DetailFrame onBack={() => select(undefined)}>
            <FriendRequestCard
              key={selection.id}
              id={selection.id}
              agentId={agentId}
              friendOf={friendOf}
              friendsComplete={!friends.hasNextPage}
              protectedId={agentId ? owner?.id : undefined}
              onChat={(userId) => void chat(userId).catch(setError)}
              onAddFriend={
                agentId ? undefined : (person) => select({ kind: 'find', query: person.id })
              }
              onRemoved={() => select(undefined)}
            />
          </DetailFrame>
        ) : selection?.kind === 'group' && selectedGroup ? (
          <DetailFrame onBack={() => select(undefined)}>
            <GroupDetail group={selectedGroup} agentId={agentId} />
          </DetailFrame>
        ) : selection?.kind === 'contact' && selectedFriend ? (
          <DetailFrame onBack={() => select(undefined)}>
            <ContactProfile
              key={selectedFriend.user.id}
              friend={selectedFriend}
              base={base}
              agentId={agentId}
              protectedId={agentId ? owner?.id : undefined}
              onChat={() => void chat(selectedFriend.user.id).catch(setError)}
              onRemoved={() => select(undefined)}
            />
          </DetailFrame>
        ) : (
          <div className={styles.contactEmpty}>
            <span aria-hidden="true">
              <Icon name="contacts" />
            </span>
            <h2>{t('Select a contact')}</h2>
            <p>{t('Select a contact to view their profile.')}</p>
          </div>
        )}
      </section>
    </main>
  );
}
