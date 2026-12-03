import styles from './CreateGroup.module.css';
import { endpoints } from '../../shared/endpoints';
import { errors } from '../../shared/protocol/constants';
import { useCallback, useRef, useState, type ReactNode } from 'react';
import { useDismiss } from '../../shared/ui/useDismiss';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import type { GroupsCreateData } from '../../shared/protocol/http';
import { Failure } from '../../shared/ui/Feedback';
import * as Dialog from '@radix-ui/react-dialog';
import { ApiError } from '../../shared/api';
import { Icon } from '../../shared/ui/Icon';
import { Toast } from '../../shared/ui/Toast';
import { MemberPicker } from './MemberPicker';

const NAME_LIMIT = 32;
export function CreateGroup({
  compact = false,
  trigger,
}: {
  compact?: boolean;
  trigger?: (open: boolean, toggle: () => void, openForm: () => void) => ReactNode;
} = {}) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false),
    [formOpen, setFormOpen] = useState(false),
    [created, setCreated] = useState(false);
  const menu = useRef<HTMLSpanElement>(null);
  const dismiss = useCallback(() => setOpen(false), []);
  useDismiss(menu, open, dismiss);
  return (
    <>
      {trigger ? (
        <span ref={menu} className="create-menu-root">
          {trigger(
            open,
            () => setOpen(!open),
            () => {
              setOpen(false);
              setFormOpen(true);
            },
          )}
        </span>
      ) : (
        <button aria-label={t('Create group')} onClick={() => setFormOpen(true)}>
          {compact ? '＋' : t('Create group')}
        </button>
      )}
      {formOpen && (
        <CreateGroupForm close={() => setFormOpen(false)} created={() => setCreated(true)} />
      )}
      {created && (
        <Toast
          kind="success"
          message={t('system.groupCreated')}
          onClose={() => setCreated(false)}
        />
      )}
    </>
  );
}
function CreateGroupForm({ close, created }: { close: () => void; created: () => void }) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const navigate = useNavigate();
  const [ids, setIds] = useState<string[]>([]),
    [name, setName] = useState(''),
    [touched, setTouched] = useState(false),
    [error, setError] = useState<unknown>(),
    [busy, setBusy] = useState(false);
  const [requestId] = useState(() => crypto.randomUUID());
  const sent = useRef<{ clientRequestId: string; name: string; memberIds: string[] } | undefined>(
    undefined,
  );
  const [locked, setLocked] = useState(false);
  const count = Array.from(name).length;
  const nameIssue =
    count > NAME_LIMIT
      ? t('Up to 32 characters')
      : touched && !name.trim()
        ? t('Enter a group name')
        : undefined;
  const valid = !!name.trim() && Array.from(name.trim()).length <= NAME_LIMIT && ids.length > 0;
  const submit = async () => {
    setTouched(true);
    if (busy || !valid) return;
    setBusy(true);
    setError(undefined);
    setLocked(true);
    sent.current ??= { clientRequestId: requestId, name: name.trim(), memberIds: ids };
    try {
      const result = await runtime.api.request<GroupsCreateData>(endpoints.groups, {
        method: 'POST',
        body: sent.current,
      });
      void runtime.chat.list().catch(() => {});
      close();
      created();
      void navigate(`/chat/${result.conversationId}`);
    } catch (cause) {
      if (
        cause instanceof ApiError &&
        cause.status === 200 &&
        ![errors.INTERNAL, errors.UNAVAILABLE].some((code) => code === cause.code)
      ) {
        sent.current = undefined;
        setLocked(false);
      }
      setError(cause);
    } finally {
      setBusy(false);
    }
  };
  const closeIfIdle = () => {
    if (!busy && !locked) close();
  };
  return (
    <Dialog.Root open onOpenChange={(value) => !value && closeIfIdle()}>
      <Dialog.Portal>
        <Dialog.Overlay className="dialog-overlay group-dialog-overlay" />
        <Dialog.Content className="dialog-content group-dialog">
          <form
            onSubmit={(event) => {
              event.preventDefault();
              void submit();
            }}
          >
            <header className="group-dialog-head">
              <button
                type="button"
                className="group-dialog-icon group-dialog-back"
                disabled={busy || locked}
                aria-label={t('Back')}
                onClick={closeIfIdle}
              >
                <Icon name="arrow-left" />
              </button>
              <Dialog.Title>{t('Create group')}</Dialog.Title>
              <Dialog.Close asChild>
                <button
                  type="button"
                  className="group-dialog-icon group-dialog-close"
                  disabled={busy || locked}
                  aria-label={t('Close')}
                >
                  <Icon name="close" />
                </button>
              </Dialog.Close>
            </header>
            <Dialog.Description className="sr-only">
              {t('Select friends and your own Agents')}
            </Dialog.Description>
            <fieldset disabled={busy || locked}>
              <div className={styles.groupNameField}>
                <div className={styles.groupNameLine}>
                  <label htmlFor="create-group-name">
                    {t('Group name')} <span aria-hidden="true">*</span>
                  </label>
                  <span className={styles.groupNameCount}>
                    {count}/{NAME_LIMIT}
                  </span>
                </div>
                <input
                  id="create-group-name"
                  value={name}
                  autoComplete="off"
                  placeholder={t('Give the group a name')}
                  aria-invalid={!!nameIssue}
                  aria-describedby="create-group-name-error"
                  onChange={(event) => setName(event.target.value)}
                  onBlur={() => setTouched(true)}
                />
                <p className={styles.groupNameError} id="create-group-name-error" role="alert">
                  {nameIssue}
                </p>
              </div>
              <MemberPicker onSelect={setIds} note={t('You join automatically as the owner')} />
            </fieldset>
            <Failure error={error} />
            <footer className="group-dialog-footer">
              <span>
                {ids.length
                  ? t('Members including you', { count: ids.length + 1 })
                  : t('Select at least one member')}
              </span>
              <div>
                <button
                  type="button"
                  className="group-dialog-secondary"
                  disabled={busy || locked}
                  onClick={closeIfIdle}
                >
                  {t('Cancel')}
                </button>
                <button className="group-dialog-primary" disabled={busy || (!valid && !locked)}>
                  {t(busy ? 'auth.sending' : locked ? 'Verify original request' : 'Create group')}
                </button>
              </div>
            </footer>
          </form>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
