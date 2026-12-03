import styles from './ConversationDetails.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import type { Conversation } from '../../shared/protocol/common';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';
import { Toast } from '../../shared/ui/Toast';
import { useDrawer } from './details/useDrawer';
import { useFriendLookup, useMemberPresence } from './details/useMemberLookups';
import { GroupName } from './details/GroupName';
import { MemberGrid } from './details/MemberGrid';
import { ProfileView } from './details/ProfileView';
import { SearchSlot } from './details/SearchSlot';
import type { Member, Modal, SearchRender } from './details/shared';
import { DetailsDialog } from './details/DetailsDialog';

type View = { kind: 'details' } | { kind: 'members' } | { kind: 'profile'; id: string };
const joinOrder = (a: Member, b: Member) =>
  a.role === b.role
    ? BigInt(a.membershipId) < BigInt(b.membershipId)
      ? -1
      : 1
    : a.role === 'owner'
      ? -1
      : 1;

/** Right overlay (desktop) or full page (mobile) with conversation profile and management. */
export function ConversationDetails({
  conversation,
  members,
  search,
}: {
  conversation: Conversation;
  members: Member[];
  search: SearchRender;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const navigate = useNavigate();
  const user = useStore(runtime.scope.store, (state) => state.user);
  const [view, setView] = useState<View>({ kind: 'details' });
  const [modal, setModal] = useState<Modal>();
  const [notice, setNotice] = useState<string>();
  const [filter, setFilter] = useState('');
  const [failure, setFailure] = useState<unknown>();
  const { open, mounted, top, panel, trigger, close, show } = useDrawer(() => {
    setView({ kind: 'details' });
    setFilter('');
  });
  const [resetId, setResetId] = useState(() => crypto.randomUUID());
  const group = conversation.kind === 'group';
  const writable = !['dissolved', 'readOnly'].includes(conversation.status ?? '');
  const sorted = [...members].sort(joinOrder);
  const owner = members.some((m) => m.role === 'owner' && m.user.id === user?.id);
  const agents = sorted.filter(
    (m) => m.user.type === 'agent' && (!group || m.user.owner?.id === user?.id),
  );
  const presenceOf = useMemberPresence(
    conversation.id,
    sorted.map((m) => m.user.id),
    open,
  );
  const profileId =
    view.kind === 'profile' ? view.id : !group && open ? conversation.peer?.id : undefined;
  const { friendOf, error: friendsError } = useFriendLookup(open, profileId);
  const refresh = () => {
    // Only this conversation's summary and members reload; nothing else re-requests.
    const summary = endpoints.conversations.get(conversation.id);
    const members = endpoints.conversations.members(conversation.id);
    return runtime.queries.invalidateQueries({
      predicate: (query) => query.queryKey[1] === summary || query.queryKey[1] === members,
    });
  };
  const chatWith = (id: string) =>
    runtime.api
      .request<Conversation>(endpoints.conversations.direct(id), { active: true })
      .then((room) => navigate(`/chat/${room.id}`));
  const actionRow = (
    icon: 'search' | 'rotate-ccw' | 'eye-off',
    label: string,
    onClick?: () => void,
  ) => (
    <button type="button" className={styles.detailsActionRow} onClick={onClick}>
      <Icon name={icon} />
      <span>{label}</span>
      <Icon name="chevron-right" />
    </button>
  );
  const searchRow = (
    <SearchSlot
      render={search}
      close={() => close(false)}
      trigger={actionRow('search', t('Find chat history'))}
    />
  );
  const hideRow = actionRow('eye-off', t('Hide conversation'), () => setModal({ kind: 'hide' }));
  const resetRow =
    writable &&
    agents.length > 0 &&
    actionRow(
      'rotate-ccw',
      t(group ? 'Reset my Agent conversations' : 'New conversation context'),
      () => setModal({ kind: 'reset' }),
    );
  const profileMember =
    view.kind === 'profile' ? members.find((m) => m.user.id === view.id) : undefined;
  const peer = members.find((m) => m.user.id === conversation.peer?.id);
  const title =
    view.kind === 'members'
      ? t('Members')
      : view.kind === 'profile' || !group
        ? t('Personal profile')
        : t('Group details');
  const grid = (list: Member[]) => (
    <MemberGrid
      members={list}
      self={user?.id}
      presence={presenceOf}
      canRemove={owner && writable}
      canInvite={writable}
      onOpen={(member) => setView({ kind: 'profile', id: member.user.id })}
      onRemove={(member) => setModal({ kind: 'remove', member })}
      onInvite={() => setModal({ kind: 'invite' })}
    />
  );
  const needle = filter.trim().toLocaleLowerCase();
  const matching = sorted.filter((m) =>
    `${m.user.nickname} ${friendOf(m.user.id)?.remark ?? ''}`.toLocaleLowerCase().includes(needle),
  );
  const content =
    view.kind === 'members' ? (
      <>
        <label className={styles.detailsSearch}>
          <Icon name="search" />
          <input
            // eslint-disable-next-line jsx-a11y/no-autofocus -- focus follows the action that opened this field
            autoFocus
            value={filter}
            aria-label={t('Search members')}
            placeholder={t('Search members')}
            onChange={(event) => setFilter(event.target.value)}
          />
        </label>
        {matching.length ? (
          grid(matching)
        ) : (
          <p className={styles.detailsEmpty}>{t('No matching members')}</p>
        )}
      </>
    ) : profileMember ? (
      <ProfileView
        user={profileMember.user}
        friend={friendOf(profileMember.user.id)}
        self={profileMember.user.id === user?.id}
        onChat={
          friendOf(profileMember.user.id) && profileMember.user.id !== user?.id
            ? () => void chatWith(profileMember.user.id).catch(setFailure)
            : undefined
        }
      />
    ) : group ? (
      <>
        <p className={styles.detailsLabel}>{t('Group name')}</p>
        <GroupName
          name={conversation.name ?? ''}
          editable={owner && writable}
          onSave={(name) =>
            runtime.api
              .request(endpoints.conversations.get(conversation.id), {
                method: 'PATCH',
                body: { name },
              })
              .then(refresh)
              .then(() => setNotice(t('Group name updated')))
          }
        />
        <section className={styles.detailsMembers}>
          <div className={styles.detailsSectionHead}>
            <h3>
              {t('Members')} <span>{members.length}</span>
            </h3>
            <button
              type="button"
              className={styles.detailsTextLink}
              onClick={() => {
                setFilter('');
                setView({ kind: 'members' });
              }}
            >
              {t('View all')}
              <Icon name="chevron-right" />
            </button>
          </div>
          {grid(sorted.slice(0, 7))}
        </section>
        <div className={styles.detailsActions}>
          {searchRow}
          {resetRow}
          {hideRow}
        </div>
        {writable ? (
          <div className={styles.detailsDangerZone}>
            <button
              type="button"
              className="details-secondary danger-text"
              onClick={() => setModal({ kind: 'leave' })}
            >
              {t('Leave group')}
            </button>
            {owner && (
              <button
                type="button"
                className="details-danger"
                onClick={() => setModal({ kind: 'dissolve' })}
              >
                {t('Dissolve group')}
              </button>
            )}
          </div>
        ) : (
          <p className={styles.detailsEmpty}>
            {t(conversation.status === 'dissolved' ? 'Group dissolved' : 'Read-only conversation')}
          </p>
        )}
      </>
    ) : (
      <>
        {peer && <ProfileView user={peer.user} friend={friendOf(peer.user.id)} self={false} />}
        <div className={styles.detailsActions}>
          {searchRow}
          {resetRow}
          {hideRow}
        </div>
      </>
    );

  return (
    <>
      <button
        ref={trigger}
        type="button"
        className="room-details-trigger"
        aria-label={t('Conversation details')}
        aria-expanded={open}
        onClick={() => (open ? close() : show())}
      >
        <Icon name="more" />
      </button>
      {mounted && (
        // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions -- keyboard handling for the dialog or window splitter that contains the focus
        <aside
          ref={panel}
          className={cx(styles.detailsPanel, open ? 'is-open' : styles.isClosing)}
          style={{ top }}
          tabIndex={-1}
          aria-label={title}
          onKeyDown={(event) => {
            const target = event.target as HTMLElement;
            if (event.key === 'Escape' && !modal && !target.closest('[role="dialog"]')) close();
          }}
        >
          <header className={styles.detailsHead}>
            <button
              type="button"
              className={cx(
                'details-icon',
                styles.detailsBack,
                view.kind === 'details' ? styles.mobileOnly : '',
              )}
              aria-label={t('Back')}
              onClick={() => (view.kind === 'details' ? close() : setView({ kind: 'details' }))}
            >
              <Icon name="arrow-left" />
            </button>
            <h2>{title}</h2>
          </header>
          <div className={styles.detailsScroll}>
            <Failure error={friendsError ?? failure} />
            {content}
          </div>
        </aside>
      )}
      {modal && (
        <DetailsDialog
          modal={modal}
          conversation={conversation}
          members={members}
          agents={agents}
          owner={owner}
          resetId={resetId}
          presenceOf={presenceOf}
          refresh={refresh}
          notify={setNotice}
          onResetDone={() => setResetId(crypto.randomUUID())}
          onClose={() => setModal(undefined)}
        />
      )}
      {notice && <Toast kind="success" message={notice} onClose={() => setNotice(undefined)} />}
    </>
  );
}
