import styles from './SettingsPage.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { intervals } from '../../shared/intervals';
import { useState } from 'react';
import * as Dialog from '@radix-ui/react-dialog';
import { useStore } from 'zustand';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import { ProfileEditor } from '../../shared/ui/ProfileEditor';
import { Field } from '../../shared/ui/Field';
import { Failure } from '../../shared/ui/Feedback';
import { passwordIssue } from '../../shared/password';
import { Toast } from '../../shared/ui/Toast';
import { LanguagePicker } from '../../shared/ui/LanguagePicker';
import { useResource } from '../../shared/resource';
import type { AuthMeData } from '../../shared/protocol/http';
import { Icon } from '../../shared/ui/Icon';
export default function SettingsPage() {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const user = useStore(runtime.scope.store, (s) => s.user)!;
  const self = useResource<AuthMeData>(endpoints.me);
  const [passwordOpen, setPasswordOpen] = useState(false),
    [deactivateOpen, setDeactivateOpen] = useState(false),
    [toast, setToast] = useState<string>(),
    [logoutError, setLogoutError] = useState<unknown>(),
    [loggingOut, setLoggingOut] = useState(false);
  return (
    <main className={cx('page', styles.settingsPage)}>
      <header className={styles.profilePageHeader}>
        <h1>{t('nav.settings')}</h1>
      </header>
      <ProfileEditor
        profile={user}
        email={self.data?.email}
        onSaved={(profile) => {
          runtime.scope.accept(runtime.scope.generation, profile);
          // Only the account record carries what was just saved; every other query is unaffected.
          void runtime.invalidate(endpoints.me);
        }}
      />
      {toast && (
        <Toast
          message={toast}
          kind="success"
          duration={intervals.successFeedback}
          onClose={() => setToast(undefined)}
        />
      )}
      <section className={styles.settingsActions}>
        <button className={styles.settingsAction} onClick={() => setPasswordOpen(true)}>
          <strong>{t('Change password')}</strong>
          <span>{t('Change password hint')}</span>
        </button>
        <button
          className={cx(styles.settingsAction, styles.dangerAction)}
          onClick={() => setDeactivateOpen(true)}
        >
          <strong>{t('Deactivate account')}</strong>
          <span>{t('Deactivate account hint')}</span>
        </button>
      </section>
      <section className={styles.profileMobileAccount}>
        <div className={styles.profileMobileLanguage}>
          <span>
            <Icon name="globe" />
            {t('app.language')}
          </span>
          <LanguagePicker />
        </div>
        <button
          type="button"
          className={styles.profileLogout}
          disabled={loggingOut}
          onClick={() => {
            setLoggingOut(true);
            setLogoutError(undefined);
            void runtime.auth.logout().catch(setLogoutError);
          }}
        >
          <Icon name="logout" />
          {t('auth.logout')}
        </button>
        <Failure error={logoutError} />
      </section>
      <PasswordDialog
        open={passwordOpen}
        onOpenChange={setPasswordOpen}
        onSuccess={() => setToast(t('Password changed'))}
      />
      <DeactivateDialog open={deactivateOpen} onOpenChange={setDeactivateOpen} />
    </main>
  );
}

function PasswordDialog({
  open,
  onOpenChange,
  onSuccess,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onSuccess: () => void;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const [oldPassword, setOldPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  const [newError, setNewError] = useState('');
  const submit = async (event: React.FormEvent) => {
    event.preventDefault();
    const issue = passwordIssue(newPassword);
    if (!oldPassword) {
      setError(new Error(t('Current password required')));
      return;
    }
    if (issue) {
      setNewError(t(`auth.password${issue[0].toUpperCase()}${issue.slice(1)}`));
      return;
    }
    setBusy(true);
    setError(undefined);
    setNewError('');
    try {
      await runtime.api.request(endpoints.myPassword, {
        method: 'POST',
        body: { oldPassword, newPassword },
      });
      setOldPassword('');
      setNewPassword('');
      onOpenChange(false);
      onSuccess();
    } catch (cause) {
      setError(cause);
    } finally {
      setBusy(false);
    }
  };
  return (
    <Dialog.Root
      open={open}
      onOpenChange={(value) => {
        if (!busy) {
          onOpenChange(value);
          if (!value) {
            setOldPassword('');
            setNewPassword('');
            setError(undefined);
            setNewError('');
          }
        }
      }}
    >
      <Dialog.Portal>
        <Dialog.Overlay className="dialog-overlay" />
        <Dialog.Content className={cx('dialog-content', styles.settingsDialog)}>
          <Dialog.Title>{t('Change password')}</Dialog.Title>
          <Dialog.Description>{t('Password change explanation')}</Dialog.Description>
          <form onSubmit={(event) => void submit(event)}>
            <fieldset disabled={busy}>
              <Field
                label={t('Current password')}
                name="oldPassword"
                type="password"
                value={oldPassword}
                onChange={(event) => setOldPassword(event.target.value)}
                required
                autoComplete="current-password"
              />
              <Field
                label={t('auth.newPassword')}
                name="newPassword"
                type="password"
                value={newPassword}
                onChange={(event) => {
                  setNewPassword(event.target.value);
                  if (newError) setNewError('');
                }}
                required
                autoComplete="new-password"
              />
              <p className="password-helper">{t('auth.passwordHelper')}</p>
              {newError && (
                <p className={styles.errorField} role="alert">
                  {newError}
                </p>
              )}
              <p className={styles.settingsNote}>{t('Password change session note')}</p>
              <Failure error={error} />
              <div className="actions">
                <Dialog.Close asChild>
                  <button type="button" disabled={busy}>
                    {t('Cancel')}
                  </button>
                </Dialog.Close>
                <button className="primary" disabled={busy}>
                  {t(busy ? 'Changing password' : 'Change password')}
                </button>
              </div>
            </fieldset>
          </form>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

function DeactivateDialog({
  open,
  onOpenChange,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const [password, setPassword] = useState('');
  const [ack, setAck] = useState(false);
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  const submit = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!password || !ack || busy) return;
    setBusy(true);
    setError(undefined);
    try {
      await runtime.api.request(endpoints.me, { method: 'DELETE', body: { password } });
      setPassword('');
      setAck(false);
      runtime.scope.invalidate(runtime.scope.generation);
      onOpenChange(false);
    } catch (cause) {
      setError(cause);
    } finally {
      setBusy(false);
    }
  };
  return (
    <Dialog.Root
      open={open}
      onOpenChange={(value) => {
        if (!busy) {
          onOpenChange(value);
          if (!value) {
            setPassword('');
            setAck(false);
            setError(undefined);
          }
        }
      }}
    >
      <Dialog.Portal>
        <Dialog.Overlay className="dialog-overlay" />
        <Dialog.Content
          className={cx('dialog-content', styles.settingsDialog, styles.deactivationDialog)}
        >
          <Dialog.Title>{t('Deactivate account')}</Dialog.Title>
          <Dialog.Description>{t('Deactivation explanation')}</Dialog.Description>
          <ul className={styles.deactivationImpact}>
            <li>{t('Deactivation profile impact')}</li>
            <li>{t('Deactivation agent impact')}</li>
            <li>{t('Deactivation group impact')}</li>
            <li>{t('Deactivation message impact')}</li>
          </ul>
          <form onSubmit={(event) => void submit(event)}>
            <fieldset disabled={busy}>
              <Field
                label={t('Current password')}
                name="password"
                type="password"
                value={password}
                onChange={(event) => setPassword(event.target.value)}
                required
                autoComplete="current-password"
              />
              <label className={styles.acknowledgement}>
                <input
                  type="checkbox"
                  checked={ack}
                  onChange={(event) => setAck(event.target.checked)}
                />{' '}
                {t('Deactivation acknowledgement')}
              </label>
              <Failure error={error} />
              <div className="actions">
                <Dialog.Close asChild>
                  <button type="button" disabled={busy}>
                    {t('Cancel')}
                  </button>
                </Dialog.Close>
                <button className="danger" disabled={busy || !password || !ack}>
                  {t(busy ? 'Deactivating account' : 'Confirm deactivation')}
                </button>
              </div>
            </fieldset>
          </form>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
