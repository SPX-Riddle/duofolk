import { endpoints } from '../../shared/endpoints';
import { intervals } from '../../shared/intervals';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import { useResource } from '../../shared/resource';
import type { FriendRequestsGetData } from '../../shared/protocol/http';
import type { Profile } from '../../shared/protocol/common';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';
import { Toast } from '../../shared/ui/Toast';
import { formatTime } from '../../shared/time';
import { ContactProfile, RemarkField, type Friend } from './ContactProfile';
import { DataRow } from './DataRow';
import { ProfileHeader } from './ProfileHeader';

type Action = 'accept' | 'reject' | 'withdraw';
const notices: Record<Action, string> = {
  accept: 'You are now friends',
  reject: 'Friend request rejected',
  withdraw: 'Friend request withdrawn',
};

/**
 * Pending requests show the request details; processed ones show the counterpart's
 * normal profile according to the current friendship, never the old request state.
 */
export function FriendRequestCard({
  id,
  agentId,
  friendOf,
  friendsComplete = true,
  protectedId,
  onChat,
  onAddFriend,
  onRemoved,
}: {
  id: string;
  agentId?: string;
  friendOf?: (userId: string) => Friend | undefined;
  /** False while later friend pages are unloaded, so a missing friend is not proof. */
  friendsComplete?: boolean;
  protectedId?: string;
  onChat?: (userId: string) => void;
  onAddFriend?: (person: Profile) => void;
  onRemoved?: () => void;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const viewer = useStore(runtime.scope.store, (state) => agentId ?? state.user?.id);
  const zone = useStore(runtime.ui, (state) => state.displayTimeZone);
  const base = endpoints.actingBase(agentId);
  const request = useResource<FriendRequestsGetData>(
    endpoints.friendRequest(id, undefined, base),
    true,
    intervals.poll,
  );
  const peerId = request.data
    ? request.data.fromId === viewer
      ? request.data.toId
      : request.data.fromId
    : undefined;
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [notice, setNotice] = useState<string>();
  // Applied to the new contact on accept; nothing is stored before then.
  const [remark, setRemark] = useState('');
  const act = async (action: Action) => {
    if (busy) return;
    setBusy(true);
    setError(undefined);
    try {
      await runtime.api.request(
        endpoints.friendRequest(id, action === 'withdraw' ? undefined : action, base),
        {
          method: action === 'withdraw' ? 'DELETE' : 'POST',
          ...(action === 'withdraw' ? {} : { body: action === 'accept' ? { remark } : {} }),
        },
      );
      setNotice(t(notices[action]));
      await runtime.invalidate(...endpoints.friendRoutes(agentId));
    } catch (cause) {
      setError(cause);
      void request.refetch();
    } finally {
      setBusy(false);
    }
  };
  const data = request.data;
  const friend = peerId ? friendOf?.(peerId) : undefined;
  // The request carries the counterpart; one that no longer exists stays actionable under its ID.
  const peer: Profile | undefined = data?.peer;
  const person: Profile | undefined =
    peer ??
    friend?.user ??
    (peerId ? { id: peerId, type: 'human', nickname: peerId, language: 'en' } : undefined);
  const incoming = data?.toId === viewer;
  let content = null;
  if (data && person) {
    if (data.status !== 'pending' && friend) {
      content = (
        <ContactProfile
          key={friend.user.id}
          friend={friend}
          base={base}
          agentId={agentId}
          protectedId={protectedId}
          onChat={() => onChat?.(friend.user.id)}
          onRemoved={() => onRemoved?.()}
        />
      );
    } else {
      content = (
        <div className="cbook-profile">
          <ProfileHeader person={person} title={remark || person.nickname} />
          {incoming && data.status === 'pending' ? (
            <RemarkField remark={remark} onSave={setRemark} />
          ) : (
            <DataRow label={t('Remark')}>
              <p className="cbook-placeholder">{t('No remark')}</p>
            </DataRow>
          )}
          <DataRow label={t('Bio')}>
            <p>{person.bio || '—'}</p>
          </DataRow>
          {data.status === 'pending' ? (
            <>
              <DataRow label={t('Request message')}>
                <p>{data.message || '—'}</p>
              </DataRow>
              <DataRow label={t('Requested at')}>
                <p>
                  <time dateTime={data.createdAt}>{formatTime(data.createdAt, zone)}</time>
                </p>
              </DataRow>
              <DataRow label={t('Status')}>
                <p>{t(incoming ? 'friendRequest.pending' : 'Waiting for approval')}</p>
              </DataRow>
              {incoming ? (
                <div className="cbook-actions">
                  <button disabled={busy} className="primary" onClick={() => void act('accept')}>
                    {t('Accept')}
                  </button>
                  <button disabled={busy} className="secondary" onClick={() => void act('reject')}>
                    {t('Reject')}
                  </button>
                </div>
              ) : (
                !agentId && (
                  <div className="cbook-actions">
                    <button
                      disabled={busy}
                      className="secondary"
                      onClick={() => void act('withdraw')}
                    >
                      {t('Withdraw')}
                    </button>
                  </div>
                )
              )}
            </>
          ) : (
            friendsComplete &&
            onAddFriend &&
            peer && (
              <div className="cbook-actions">
                <button className="primary" onClick={() => onAddFriend(peer)}>
                  <Icon name="user-plus" />
                  {t('Add friend')}
                </button>
              </div>
            )
          )}
        </div>
      );
    }
  }
  return (
    <>
      {notice && <Toast kind="success" message={notice} onClose={() => setNotice(undefined)} />}
      <Failure error={error ?? request.error} />
      {request.isLoading || (data && !person) ? <p role="status">{t('app.loading')}</p> : content}
    </>
  );
}
