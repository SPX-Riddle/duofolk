import { adminEndpoints } from './api';
import { useState } from 'react';
import { useStore } from 'zustand';
import type {
  AdminListData,
  AdminCreateData,
  AdminResetPasswordData,
} from '../../shared/protocol/http';
import type { AdminRuntime } from './runtime';
import { useAdminData } from './useAdminData';
import { Field } from '../../shared/ui/Field';
import { Confirm } from '../../shared/ui/Confirm';
import { useTranslation } from 'react-i18next';
import { Failure } from '../../shared/ui/Feedback';
import { StatusPill } from './StatusPill';
import styles from './Administrators.module.css';
export function Administrators({ runtime }: { runtime: AdminRuntime }) {
  const { t } = useTranslation();
  const [after, setAfter] = useState<string>(),
    [secret, setSecret] = useState(''),
    [error, setError] = useState<unknown>();
  const result = useAdminData<AdminListData>(runtime, adminEndpoints.admins({ after, limit: 100 }));
  const current = useStore(runtime.store, (s) => s.admin);
  const update = async (id: string, body: unknown) => {
    await runtime.api.request(adminEndpoints.admin(id), { method: 'PATCH', body });
    result.refresh();
  };
  return (
    <section>
      <h1>{t('Administrators')}</h1>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          const data = new FormData(e.currentTarget);
          void runtime.api
            .request<AdminCreateData>(adminEndpoints.admins(), {
              method: 'POST',
              body: { username: data.get('username'), role: data.get('role') },
            })
            .then((r) => {
              setSecret(r.initialPassword);
              result.refresh();
            })
            .catch(setError);
        }}
      >
        <Field label={t('Username')} name="username" pattern="[a-z0-9_-]{3,32}" required />
        <select aria-label={t('Role')} name="role">
          <option value="admin">{t('Administrator')}</option>
          <option value="superAdmin">{t('Super administrator')}</option>
        </select>
        <button>{t('Create administrator')}</button>
      </form>
      {secret && (
        <div className="notice">
          <p>{t('Copy this temporary password securely. It is not stored in the browser.')}</p>
          <code>{secret}</code>
          <button onClick={() => setSecret('')}>{t('Dismiss')}</button>
        </div>
      )}
      <Failure error={error ?? result.error} />
      <div className={styles.tableWrap}>
        <table className={styles.table}>
          <thead>
            <tr>
              <th>{t('Username')}</th>
              <th>{t('Role')}</th>
              <th>{t('Status')}</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {result.data?.map((a) => (
              <tr key={a.id}>
                <td>
                  <strong>{a.username}</strong>
                  {a.id === current?.id && <small className={styles.current}>{t('You')}</small>}
                </td>
                <td>{t(a.role === 'superAdmin' ? 'Super administrator' : 'Administrator')}</td>
                <td>
                  <StatusPill
                    label={t(a.status === 'enabled' ? 'Enabled' : 'Disabled')}
                    tone={a.status === 'enabled' ? 'success' : 'muted'}
                  />
                </td>
                <td className={styles.actions}>
                  {a.id !== current?.id && (
                    <>
                      <Confirm
                        label={t(a.status === 'enabled' ? 'Disable' : 'Enable')}
                        description={t('This invalidates existing administrator sessions.')}
                        action={() =>
                          update(a.id, {
                            status: a.status === 'enabled' ? 'disabled' : 'enabled',
                          })
                        }
                      />
                      <Confirm
                        label={t(
                          a.role === 'admin'
                            ? 'Promote to super administrator'
                            : 'Demote to administrator',
                        )}
                        description={t('This changes administrator permissions.')}
                        action={() =>
                          update(a.id, { role: a.role === 'admin' ? 'superAdmin' : 'admin' })
                        }
                      />
                    </>
                  )}
                  {a.role === 'admin' && (
                    <Confirm
                      label={t('Reset password')}
                      description={t('Existing sessions will be invalidated.')}
                      action={async () => {
                        const r = await runtime.api.request<AdminResetPasswordData>(
                          adminEndpoints.adminResetPassword(a.id),
                          { method: 'POST', body: {} },
                        );
                        setSecret(r.initialPassword);
                        result.refresh();
                      }}
                    />
                  )}
                  {a.role === 'admin' && (
                    <details className={styles.passwordEditor}>
                      <summary>{t('Set new password')}</summary>
                      <form
                        onSubmit={(e) => {
                          e.preventDefault();
                          const form = e.currentTarget;
                          void runtime.api
                            .request(adminEndpoints.adminPassword(a.id), {
                              method: 'PUT',
                              body: { newPassword: new FormData(form).get('password') },
                            })
                            .then(() => {
                              form.reset();
                              result.refresh();
                            })
                            .catch(setError);
                        }}
                      >
                        <Field
                          label={t('Set new password')}
                          type="password"
                          name="password"
                          minLength={15}
                          maxLength={128}
                          required
                        />
                        <button>{t('Save')}</button>
                      </form>
                    </details>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {result.data?.length === 100 && (
        <button onClick={() => setAfter(result.data?.at(-1)?.id)}>{t('Next page')}</button>
      )}
    </section>
  );
}
