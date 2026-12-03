import styles from './RequestNotice.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { query } from '../../shared/operations';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import type { Conversation, Profile } from '../../shared/protocol/common';
import type { FriendRequestsGetData } from '../../shared/protocol/http';
import { useRuntime } from '../../app/context';
import { useResource } from '../../shared/resource';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';
import { PersonLine } from './PersonLine';
import { useDisplayName } from '../../shared/displayName';

/** Friend-request notices follow the request's current state, not the state at delivery. */
export function RequestNotice({
  requestId,
  asAgent,
  accepted,
}: {
  requestId: string;
  asAgent?: string;
  accepted: boolean;
}) {
  const { t } = useTranslation();
  const nameOf = useDisplayName(asAgent);
  const runtime = useRuntime();
  const navigate = useNavigate();
  const viewer = useStore(runtime.scope.store, (state) => asAgent ?? state.user?.id);
  const base = endpoints.actingBase(asAgent);
  const request = useResource<FriendRequestsGetData>(
    endpoints.friendRequest(requestId, undefined, base),
  );
  const peerId = request.data
    ? request.data.fromId === viewer
      ? request.data.toId
      : request.data.fromId
    : undefined;
  const profile = useResource<Profile>(peerId ? endpoints.users.get(peerId) : null);
  const [busy, setBusy] = useState<'accept' | 'reject'>();
  const [error, setError] = useState<unknown>();
  const act = async (action: 'accept' | 'reject') => {
    if (busy) return;
    setBusy(action);
    setError(undefined);
    try {
      await runtime.api.request(endpoints.friendRequest(requestId, action, base), {
        method: 'POST',
        body: {},
      });
      await runtime.invalidate(...endpoints.friendRoutes(asAgent));
    } catch (cause) {
      setError(cause);
    } finally {
      setBusy(undefined);
    }
  };
  const chat = async () => {
    if (!peerId) return;
    try {
      const room = await runtime.api.request<Conversation>(
        endpoints.conversations.direct(peerId, { asAgent }),
      );
      void navigate(`/chat/${room.id}${query({ asAgent })}`);
    } catch (cause) {
      setError(cause);
    }
  };
  const data = request.data;
  const chatLink = (
    <button type="button" className={cx('notice-link', 'push')} onClick={() => void chat()}>
      {t(asAgent ? 'View chat' : 'Send message')}
      <Icon name="chevron-right" />
    </button>
  );
  if (accepted)
    return (
      <>
        <p className="notice-copy">
          {t('{{name}} accepted your friend request.', {
            name: profile.data ? nameOf(profile.data) : '…',
          })}
        </p>
        <Failure error={error ?? request.error} />
        <div className="notice-actions">{chatLink}</div>
      </>
    );
  return (
    <>
      <PersonLine profile={profile.data} asAgent={asAgent} />
      {data?.message && <p className="notice-copy">{data.message}</p>}
      <Failure error={error ?? request.error} />
      {data && (
        <div className="notice-actions">
          {data.status === 'pending' && data.toId === viewer ? (
            <>
              <button
                type="button"
                className="primary"
                disabled={!!busy}
                onClick={() => void act('accept')}
              >
                {t(busy === 'accept' ? 'Processing…' : 'Accept')}
              </button>
              <button
                type="button"
                className="secondary"
                disabled={!!busy}
                onClick={() => void act('reject')}
              >
                {t('Reject')}
              </button>
              <Link className={cx('notice-link', 'push')} to={`/contacts${query({ asAgent })}`}>
                {t('View profile')}
                <Icon name="chevron-right" />
              </Link>
            </>
          ) : (
            <>
              <span className={cx(styles.noticeOutcome, data.status === 'accepted' ? '' : 'muted')}>
                <Icon name={data.status === 'accepted' ? 'check' : 'minus'} />
                {t(
                  data.status === 'pending'
                    ? 'Waiting for approval'
                    : `friendRequest.${data.status}`,
                )}
              </span>
              {data.status === 'accepted' && chatLink}
            </>
          )}
        </div>
      )}
    </>
  );
}
