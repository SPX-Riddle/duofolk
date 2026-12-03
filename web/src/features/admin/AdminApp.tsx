import styles from './AdminApp.module.css';
import { formText } from '../../shared/operations';
import { useState, useEffect } from 'react';
import { Link, Navigate, NavLink, Route, Routes, useParams } from 'react-router-dom';
import { useStore } from 'zustand';
import { createAdminRuntime, type AdminRuntime } from './runtime';
import { Field } from '../../shared/ui/Field';
import { LanguagePicker } from '../../shared/ui/LanguagePicker';
import { Password } from './Password';
import { Users } from './Users';
import { UserDetail } from './UserDetail';
import { Invites } from './Invites';
import { Administrators } from './Administrators';
import { useTranslation } from 'react-i18next';
import { Failure } from '../../shared/ui/Feedback';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { Icon } from '../../shared/ui/Icon';
export default function AdminApp() {
  const { t } = useTranslation();
  const [runtime] = useState(createAdminRuntime);
  const state = useStore(runtime.store);
  const generation = useStore(runtime.scope.store, (s) => s.generation);
  const [error, setError] = useState<unknown>();
  useEffect(() => {
    runtime.start();
    return () => runtime.stop();
  }, [runtime]);
  if (state.checking) return <p>{t('app.loading')}</p>;
  if (!state.admin) {
    return (
      <main className={styles.adminLogin}>
        <header>
          <Link className="brand" to="/admin">
            <span className="brand-mark" aria-hidden="true">
              d
            </span>
            duofolk
          </Link>
          <LanguagePicker variant="pill" />
        </header>
        <Failure error={error ?? state.error} />
        <form
          className={styles.adminLoginCard}
          onSubmit={(e) => {
            e.preventDefault();
            const data = new FormData(e.currentTarget);
            setError(undefined);
            void runtime
              .login(formText(data, 'username'), formText(data, 'password'))
              .catch(setError);
          }}
        >
          <span className={styles.adminEyebrow}>{t('Administration')}</span>
          <h1>{t('Administrator sign in')}</h1>
          <Field label={t('Username')} name="username" required autoComplete="username" />
          <Field
            label={t('auth.password')}
            name="password"
            type="password"
            required
            autoComplete="current-password"
          />
          <button className="primary">{t('auth.login')}</button>
        </form>
      </main>
    );
  }
  return (
    <main className={styles.adminShell}>
      <nav className={styles.adminNav} aria-label={t('Administration')}>
        <Link className={styles.adminBrand} to="/admin/users">
          <span className="brand-mark" aria-hidden="true">
            d
          </span>
          <span>duofolk</span>
        </Link>
        <p>{t('Administration')}</p>
        <div className={styles.adminNavLinks}>
          <NavLink to="/admin/users">
            <Icon name="users" />
            {t('Users and Agents')}
          </NavLink>
          <NavLink to="/admin/invites">
            <Icon name="copy" />
            {t('Invitation codes')}
          </NavLink>
          {state.admin.role === 'superAdmin' && (
            <NavLink to="/admin/admins">
              <Icon name="shield" />
              {t('Administrators')}
            </NavLink>
          )}
          <NavLink to="/admin/password">
            <Icon name="settings" />
            {t('Change password')}
          </NavLink>
        </div>
        <span className={styles.adminNavSpacer} />
        <div className={styles.adminAccount}>
          <IdentityAvatar nickname={state.admin.username} type="human" />
          <span>
            <strong>{state.admin.username}</strong>
            <small>
              {t(state.admin.role === 'superAdmin' ? 'Super administrator' : 'Administrator')}
            </small>
          </span>
          <button
            type="button"
            aria-label={t('auth.logout')}
            title={t('auth.logout')}
            onClick={() => {
              void runtime.logout().catch(setError);
            }}
          >
            <Icon name="logout" />
          </button>
        </div>
      </nav>
      <section className={styles.adminContent}>
        <Failure
          error={error ?? state.error}
          retry={() => {
            void runtime.refresh();
          }}
        />
        {state.admin.mustChangePassword ? (
          <Password runtime={runtime} />
        ) : (
          <div key={generation}>
            <Routes>
              <Route path="users" element={<Users runtime={runtime} />} />
              <Route path="users/:id" element={<UserDetailRoute runtime={runtime} />} />
              <Route path="invites" element={<Invites runtime={runtime} />} />
              <Route
                path="admins"
                element={
                  state.admin.role === 'superAdmin' ? (
                    <Administrators runtime={runtime} />
                  ) : (
                    <Navigate to="/admin/users" replace />
                  )
                }
              />
              <Route path="password" element={<Password runtime={runtime} />} />
              <Route path="*" element={<Navigate to="/admin/users" replace />} />
            </Routes>
          </div>
        )}
      </section>
    </main>
  );
}

function UserDetailRoute({ runtime }: { runtime: AdminRuntime }) {
  const { id } = useParams();
  return <UserDetail key={id} runtime={runtime} />;
}
