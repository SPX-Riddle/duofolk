import styles from './LocalSends.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { errors } from '../../shared/protocol/constants';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import type { FriendRequestsCreateData } from '../../shared/protocol/http';
import { Markdown } from '../../shared/markdown/Markdown';
import { messageTime } from '../../shared/time';
import { Failure } from '../../shared/ui/Feedback';
import { Toast } from '../../shared/ui/Toast';
import { canResend } from './controller';
import type { Intent } from './model';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';

/**
 * The bubbles of this page's own sends that have not become server messages yet: the local
 * copy while it waits for its receipt, and a refused or unconfirmed send with its reason.
 */
export function LocalSends({ id, peerId }: { id: string; peerId?: string }) {
  const runtime = useRuntime();
  const intents = useStore(runtime.chat.store, (state) => state.intents);
  const unplaced = Object.entries(intents)
    .filter(([, intent]) => intent.frame.data.conversationId === id && !intent.message)
    .sort(([a], [b]) => a.localeCompare(b));
  if (!unplaced.length) return null;
  return (
    <div className="rejected-messages">
      {unplaced.map(([key, intent]) => (
        <LocalSend key={key} intent={intent} peerId={peerId} />
      ))}
    </div>
  );
}

/** The spinner appears only after the first second without a receipt. */
function SendSpinner({ since }: { since: number }) {
  const { t } = useTranslation();
  const [waiting, setWaiting] = useState(false);
  useEffect(() => {
    const timer = setTimeout(() => setWaiting(true), Math.max(0, 1000 - (Date.now() - since)));
    return () => clearTimeout(timer);
  }, [since]);
  if (!waiting) return null;
  return (
    <span className={styles.sendSpinner} role="status" aria-label={t('send.pending')}>
      <i />
      <i />
      <i />
    </span>
  );
}

export function LocalSend({ intent, peerId }: { intent: Intent; peerId?: string }) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const user = useStore(runtime.scope.store, (state) => state.user);
  const zone = useStore(runtime.ui, (state) => state.displayTimeZone);
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [notice, setNotice] = useState<string>();
  const content = intent.frame.data.content;
  const failed = intent.status === 'failed';
  const unconfirmed = intent.status === 'unconfirmed';
  const apply = async () => {
    if (!peerId || busy) return;
    setBusy(true);
    setError(undefined);
    try {
      const created = await runtime.api.request<FriendRequestsCreateData>(
        endpoints.friendRequests(),
        {
          method: 'POST',
          body: {
            targetId: peerId,
            message: t('I am {{name}}', { name: user?.nickname ?? '' }),
            remark: '',
          },
        },
      );
      setNotice(t(created.status === 'accepted' ? 'You are now friends' : 'Friend request sent'));
      void runtime.invalidate(...endpoints.friendRoutes());
    } catch (cause) {
      setError(cause);
    } finally {
      setBusy(false);
    }
  };
  const sentAt = intent.message?.sentAt ?? intent.frame.data.requestCreatedAt;
  return (
    <article className={cx('message', 'own', styles.rejectedMessage)}>
      {notice && <Toast kind="success" message={notice} onClose={() => setNotice(undefined)} />}
      <IdentityAvatar nickname={user?.nickname ?? 'D'} avatarUrl={user?.avatarUrl} type="human" />
      <div className="message-content">
        <header className="meta">
          <strong className="author">{user?.nickname}</strong>
          <time title={sentAt}>{messageTime(sentAt, zone)}</time>
        </header>
        <div className={styles.rejectedLine}>
          {(failed || unconfirmed) && (
            <button
              type="button"
              className={styles.sendFailed}
              aria-label={t(failed ? 'Message rejected' : 'Sending result is unconfirmed')}
              aria-expanded={open}
              onClick={() => setOpen((value) => !value)}
            >
              !
            </button>
          )}
          <div className="bubble">
            {content.forward ? (
              <p className="muted">{t('Forwarding messages')}</p>
            ) : (
              <Markdown text={content.text} />
            )}
            {content.attachmentIds.length > 0 && (
              <p className="muted">{`${t('Attachments')} · ${content.attachmentIds.length}`}</p>
            )}
            {intent.status === 'pending' && !intent.message && (
              <SendSpinner since={intent.createdAt} />
            )}
          </div>
        </div>
        {open && (
          <div className={styles.rejectedTip} role="note">
            {failed && intent.error !== undefined && <p>{t(`errors.${intent.error}`)}</p>}
            {unconfirmed && <p>{t('send.unconfirmed')}</p>}
            {failed && intent.error === errors.NOT_FRIENDS && peerId && (
              <button type="button" disabled={busy} onClick={() => void apply()}>
                {t('Send friend request')}
              </button>
            )}
            {((failed && canResend(intent.error)) || unconfirmed) && (
              <button
                type="button"
                onClick={() => runtime.chat.resend(intent.frame.data.clientRequestId)}
              >
                {t('Resend')}
              </button>
            )}
            <button
              type="button"
              onClick={() => runtime.chat.discard(intent.frame.data.clientRequestId)}
            >
              {t('Delete')}
            </button>
            <Failure error={error} />
          </div>
        )}
      </div>
    </article>
  );
}
