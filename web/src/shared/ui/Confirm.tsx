import styles from './Confirm.module.css';
import { cx } from '../cx';
import * as Dialog from '@radix-ui/react-dialog';
import { useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Failure } from './Feedback';
import { Icon } from './Icon';
export function Confirm({
  label,
  description,
  action,
  destructive = false,
  icon,
  triggerClassName,
  disabled = false,
  confirmLabel,
}: {
  disabled?: boolean;
  /** Text on the confirming button; defaults to a generic "Confirm". */
  confirmLabel?: string;
  label: string;
  icon?: ReactNode;
  triggerClassName?: string;
  description: ReactNode;
  action: () => unknown;
  destructive?: boolean;
}) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false),
    [busy, setBusy] = useState(false),
    [error, setError] = useState<unknown>();
  return (
    <Dialog.Root
      open={open}
      onOpenChange={(value) => {
        if (!busy) {
          setOpen(value);
          setError(undefined);
        }
      }}
    >
      <Dialog.Trigger asChild>
        <button
          type="button"
          disabled={disabled}
          className={triggerClassName ?? (destructive ? 'danger' : '')}
        >
          {icon}
          {label}
        </button>
      </Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className={cx('dialog-overlay', styles.confirmOverlay)} />
        <Dialog.Content className={cx('dialog-content', styles.confirmDialog)}>
          <header>
            <Dialog.Title>{label}</Dialog.Title>
            <Dialog.Close asChild>
              <button
                type="button"
                className={styles.confirmClose}
                disabled={busy}
                aria-label={t('Close')}
              >
                <Icon name="close" />
              </button>
            </Dialog.Close>
          </header>
          <Dialog.Description asChild>
            <div className={styles.confirmCopy}>{description}</div>
          </Dialog.Description>
          <Failure error={error} />
          <div className={styles.confirmActions}>
            <Dialog.Close asChild>
              <button type="button" className={styles.confirmSecondary} disabled={busy}>
                {t('Cancel')}
              </button>
            </Dialog.Close>
            <button
              type="button"
              disabled={busy}
              className={destructive ? styles.confirmDanger : styles.confirmPrimary}
              onClick={() => {
                setBusy(true);
                setError(undefined);
                void new Promise((resolve) => resolve(action()))
                  .then(() => setOpen(false))
                  .catch(setError)
                  .finally(() => setBusy(false));
              }}
            >
              {busy ? t('auth.sending') : (confirmLabel ?? t('Confirm'))}
            </button>
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
