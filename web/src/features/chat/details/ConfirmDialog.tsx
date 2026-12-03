import styles from './ConfirmDialog.module.css';
import { AiTag } from '../../../shared/ui/AiTag';
import { cx } from '../../../shared/cx';
import { useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import * as Dialog from '@radix-ui/react-dialog';
import type { Profile } from '../../../shared/protocol/common';
import { Failure } from '../../../shared/ui/Feedback';
import { Icon } from '../../../shared/ui/Icon';
import { Avatar } from './Avatar';
import { useDisplayName } from '../../../shared/displayName';

/** Design-system confirmation: identifies the target, explains the result, waits for the server. */
export function ConfirmDialog({
  title,
  person,
  copy,
  extra,
  action,
  tone = 'danger',
  onClose,
  onConfirm,
}: {
  title: string;
  person?: Profile;
  copy: string;
  extra?: ReactNode;
  action: string;
  tone?: 'danger' | 'primary';
  onClose: () => void;
  onConfirm: () => Promise<unknown>;
}) {
  const nameOf = useDisplayName();
  const { t } = useTranslation();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  return (
    <Dialog.Root open onOpenChange={(value) => !value && !busy && onClose()}>
      <Dialog.Portal>
        <Dialog.Overlay className={cx('dialog-overlay', styles.detailsModalOverlay)} />
        <Dialog.Content className={cx('dialog-content', styles.detailsModal)}>
          <header>
            <Dialog.Title>{title}</Dialog.Title>
            <Dialog.Close asChild>
              <button
                type="button"
                className="details-icon"
                disabled={busy}
                aria-label={t('Close')}
              >
                <Icon name="close" />
              </button>
            </Dialog.Close>
          </header>
          <div className={styles.detailsModalBody}>
            {person && (
              <div className={styles.detailsConfirmPerson}>
                <Avatar user={person} />
                <strong>{nameOf(person)}</strong>
                {person.type === 'agent' && <AiTag />}
              </div>
            )}
            <Dialog.Description className={styles.detailsConfirmCopy}>{copy}</Dialog.Description>
            {extra && <div className={styles.detailsConfirmExtra}>{extra}</div>}
            <Failure error={error} />
          </div>
          <footer>
            <Dialog.Close asChild>
              <button type="button" className="details-secondary" disabled={busy}>
                {t('Cancel')}
              </button>
            </Dialog.Close>
            <button
              type="button"
              className={tone === 'danger' ? 'details-danger' : 'details-primary'}
              disabled={busy}
              onClick={() => {
                setBusy(true);
                setError(undefined);
                onConfirm()
                  .then(onClose, setError)
                  .finally(() => setBusy(false));
              }}
            >
              {busy ? t('auth.sending') : action}
            </button>
          </footer>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
