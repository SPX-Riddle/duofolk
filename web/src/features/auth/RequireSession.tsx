import { Navigate, Outlet } from 'react-router-dom';
import { useStore } from 'zustand';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
export function RequireSession() {
  const runtime = useRuntime();
  const session = useStore(runtime.scope.store);
  const { t } = useTranslation();
  if (session.status === 'anonymous') return <Navigate to="/login" replace />;
  if (session.status === 'checking')
    return (
      <main className="center-state" role="status">
        {t('auth.checking')}
      </main>
    );
  if (session.status === 'unavailable')
    return (
      <main className="center-state">
        <p role="alert">{t('auth.unavailable')}</p>
        <button
          onClick={() => {
            void runtime.auth.refresh(true).catch(() => {});
          }}
        >
          {t('app.retry')}
        </button>
      </main>
    );
  return <Outlet key={session.generation} />;
}
