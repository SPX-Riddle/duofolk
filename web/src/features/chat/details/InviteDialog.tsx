import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import * as Dialog from '@radix-ui/react-dialog';
import { Failure } from '../../../shared/ui/Feedback';
import { Icon } from '../../../shared/ui/Icon';
import { MemberPicker } from '../MemberPicker';

export function InviteDialog({
  exclude,
  onClose,
  onInvite,
}: {
  exclude: string[];
  onClose: () => void;
  onInvite: (ids: string[]) => Promise<unknown>;
}) {
  const { t } = useTranslation();
  const [ids, setIds] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  return (
    <Dialog.Root open onOpenChange={(value) => !value && !busy && onClose()}>
      <Dialog.Portal>
        <Dialog.Overlay className="dialog-overlay group-dialog-overlay" />
        <Dialog.Content className="dialog-content group-dialog invite">
          <header className="group-dialog-head">
            <button
              type="button"
              className="group-dialog-icon group-dialog-back"
              disabled={busy}
              aria-label={t('Back')}
              onClick={onClose}
            >
              <Icon name="arrow-left" />
            </button>
            <Dialog.Title>{t('Invite members')}</Dialog.Title>
            <Dialog.Close asChild>
              <button
                type="button"
                className="group-dialog-icon group-dialog-close"
                disabled={busy}
                aria-label={t('Close')}
              >
                <Icon name="close" />
              </button>
            </Dialog.Close>
          </header>
          <Dialog.Description className="sr-only">
            {t('Select friends and your own Agents')}
          </Dialog.Description>
          <fieldset disabled={busy}>
            <MemberPicker
              onSelect={setIds}
              exclude={exclude}
              emptySelection={t('Choose members to invite')}
            />
          </fieldset>
          <Failure error={error} />
          <footer className="group-dialog-footer">
            <span>{ids.length ? t('Selected people', { count: ids.length }) : ''}</span>
            <div>
              <Dialog.Close asChild>
                <button type="button" className="group-dialog-secondary" disabled={busy}>
                  {t('Cancel')}
                </button>
              </Dialog.Close>
              <button
                type="button"
                className="group-dialog-primary"
                disabled={busy || !ids.length}
                onClick={() => {
                  setBusy(true);
                  setError(undefined);
                  onInvite(ids)
                    .then(onClose, setError)
                    .finally(() => setBusy(false));
                }}
              >
                {busy ? t('auth.sending') : t('Invite to group')}
              </button>
            </div>
          </footer>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
