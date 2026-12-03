import styles from './ForwardMessages.module.css';
import { AiTag } from '../../shared/ui/AiTag';
import { cx } from '../../shared/cx';
import * as Dialog from '@radix-ui/react-dialog';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Icon } from '../../shared/ui/Icon';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { useProfile } from '../../shared/resource';
import { Failure } from '../../shared/ui/Feedback';
import type { ForwardTarget, Recipient } from './forwardTypes';
import { useForwardDelivery } from './useForwardDelivery';
import { useForwardRecipients } from './useForwardRecipients';
export type { ForwardTarget } from './forwardTypes';

/** A friend's avatar from what the page already knows about them; no request per recipient. */
function RecipientAvatar({ recipient }: { recipient: Recipient }) {
  const known = useProfile(recipient.peer);
  return (
    <IdentityAvatar
      nickname={known?.nickname ?? recipient.name}
      avatarUrl={known?.avatarUrl}
      type={known?.type}
      kind={recipient.group ? 'group' : known?.type}
    />
  );
}

export function ForwardMessages({
  source,
  onClose,
}: {
  source: ForwardTarget;
  /** `sent` is true once every recipient has the forwarded messages. */
  onClose: (sent?: boolean) => void;
}) {
  const { t } = useTranslation();
  const [search, setSearch] = useState('');
  const [selected, setSelected] = useState<Recipient[]>([]);
  const [note, setNote] = useState('');
  const { friends, groups, candidates, preview } = useForwardRecipients(source, search);
  const { deliveries, busy, ready, send, complete } = useForwardDelivery(
    source,
    selected,
    note,
    onClose,
  );
  const title =
    source.messageIds.length === 1
      ? 'Forward message'
      : source.mode === 'merged'
        ? 'Forward merged record'
        : 'Forward individually';
  const toggle = (recipient: Recipient, checked: boolean) =>
    setSelected((old) =>
      checked ? [...old, recipient] : old.filter((item) => item.key !== recipient.key),
    );
  const avatar = (recipient: Recipient) =>
    recipient.group ? (
      <IdentityAvatar kind="group" nickname={recipient.name} />
    ) : (
      <RecipientAvatar recipient={recipient} />
    );
  return (
    <Dialog.Root
      open
      onOpenChange={(open) => {
        if (!open && !busy) onClose();
      }}
    >
      <Dialog.Portal>
        <Dialog.Overlay className={cx('dialog-overlay', styles.forwardOverlay)} />
        <Dialog.Content className={cx('dialog-content', styles.forwardDialog)}>
          <header className={styles.forwardHead}>
            <Dialog.Title>{t(title)}</Dialog.Title>
            <Dialog.Close asChild>
              <button
                type="button"
                className={styles.forwardIcon}
                disabled={busy}
                aria-label={t('Close')}
              >
                <Icon name="close" />
              </button>
            </Dialog.Close>
          </header>
          <Dialog.Description className="sr-only">
            {t('Choose recipients to forward', { count: source.messageIds.length })}
          </Dialog.Description>
          <div className={styles.forwardGrid}>
            <div className={styles.forwardLeft}>
              <label className={styles.forwardSearch}>
                <Icon name="search" />
                <input
                  value={search}
                  onChange={(event) => setSearch(event.target.value)}
                  aria-label={t('Search recipients')}
                  placeholder={t('Search recipients')}
                />
              </label>
              <Failure error={friends.error ?? groups.error} />
              <p className={styles.forwardCaption}>{t('Recent chats')}</p>
              <div className={styles.forwardCandidates}>
                {candidates.map((recipient) => (
                  <label key={recipient.key} className={styles.forwardRow}>
                    <input
                      type="checkbox"
                      aria-label={recipient.name}
                      disabled={!!deliveries}
                      checked={selected.some((item) => item.key === recipient.key)}
                      onChange={(event) => toggle(recipient, event.target.checked)}
                    />
                    {avatar(recipient)}
                    <span className={styles.forwardName}>{recipient.name}</span>
                    {recipient.agent && <AiTag />}
                  </label>
                ))}
                {!candidates.length && (
                  <p className={styles.forwardEmpty}>
                    {t(friends.isPending || groups.isPending ? 'app.loading' : 'No matching chats')}
                  </p>
                )}
                {friends.hasNextPage && (
                  <button
                    type="button"
                    className={styles.forwardMore}
                    disabled={friends.isFetchingNextPage}
                    onClick={() => void friends.fetchNextPage()}
                  >
                    {t('More friends')}
                  </button>
                )}
                {groups.hasNextPage && (
                  <button
                    type="button"
                    className={styles.forwardMore}
                    disabled={groups.isFetchingNextPage}
                    onClick={() => void groups.fetchNextPage()}
                  >
                    {t('More groups')}
                  </button>
                )}
              </div>
            </div>
            <div className={styles.forwardRight}>
              <p className={styles.forwardLabel}>
                {t('Send to')} <span>{selected.length}</span>
              </p>
              <div className={styles.forwardChosen}>
                {selected.length ? (
                  selected.map((recipient) => {
                    const delivery = deliveries?.find(
                      (item) => item.recipient.key === recipient.key,
                    );
                    return (
                      <div className={styles.forwardChosenRow} key={recipient.key}>
                        {avatar(recipient)}
                        <span className={styles.forwardName}>{recipient.name}</span>
                        {delivery ? (
                          <span className={cx(styles.forwardStatus, delivery.status)} role="status">
                            {t(
                              delivery.status === 'sent'
                                ? 'Sent'
                                : delivery.status === 'failed'
                                  ? 'Not confirmed'
                                  : 'Sending',
                            )}
                          </span>
                        ) : (
                          <button
                            type="button"
                            className={styles.forwardIcon}
                            aria-label={`${t('Remove')} ${recipient.name}`}
                            onClick={() => toggle(recipient, false)}
                          >
                            <Icon name="close" />
                          </button>
                        )}
                      </div>
                    );
                  })
                ) : (
                  <p className={styles.forwardChoose}>{t('Choose a friend or group')}</p>
                )}
                {deliveries
                  ?.filter((delivery) => delivery.error)
                  .map((delivery) => (
                    <Failure key={delivery.recipient.key} error={delivery.error} />
                  ))}
              </div>
              <details className={styles.forwardSummary}>
                <summary>
                  <span>
                    {t(source.mode === 'merged' ? 'Chat history' : 'Forwarded messages')} ·{' '}
                    {source.messageIds.length}
                  </span>
                  <Icon name="chevron-down" />
                </summary>
                {preview.map((item) => (
                  <p key={item.id}>
                    <strong>{item.sender}</strong>
                    {item.sender ? '：' : ''}
                    {item.text.slice(0, 65)}
                  </p>
                ))}
              </details>
              <label className={styles.forwardLabel} htmlFor="forward-note">
                {t('Note · optional')}
              </label>
              <input
                id="forward-note"
                className={styles.forwardNote}
                value={note}
                disabled={!!deliveries}
                maxLength={1000}
                placeholder={t('Add a note')}
                onChange={(event) => setNote(event.target.value)}
              />
              <div className={styles.forwardFooter}>
                <button
                  type="button"
                  className={styles.forwardSecondary}
                  disabled={busy}
                  onClick={() => onClose()}
                >
                  {t(complete ? 'Close' : 'Cancel')}
                </button>
                {!complete && (
                  <button
                    type="button"
                    className={styles.forwardPrimary}
                    disabled={busy || !ready || !selected.length}
                    onClick={() => void send()}
                  >
                    {busy
                      ? t('Sending')
                      : deliveries
                        ? t('Retry unsent recipients')
                        : `${t('Send')}${selected.length ? ` (${selected.length})` : ''}`}
                  </button>
                )}
              </div>
            </div>
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
