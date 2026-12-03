import { adminEndpoints } from './api';
import { AiTag } from '../../shared/ui/AiTag';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import type { AdminUsersData } from '../../shared/protocol/http';
import type { AdminRuntime } from './runtime';
import { useAdminData } from './useAdminData';
import { useTranslation } from 'react-i18next';
import { Failure } from '../../shared/ui/Feedback';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { StatusPill, type StatusTone } from './StatusPill';
import styles from './Users.module.css';

function statusTone(status: AdminUsersData['items'][number]['status']): StatusTone {
  return status === 'active' ? 'success' : status === 'banned' ? 'danger' : 'muted';
}
export function Users({ runtime }: { runtime: AdminRuntime }) {
  const { t } = useTranslation();
  const [q, setQ] = useState(''),
    [search, setSearch] = useState(''),
    [type, setType] = useState(''),
    [status, setStatus] = useState(''),
    [cursor, setCursor] = useState<string>();
  const result = useAdminData<AdminUsersData>(
    runtime,
    adminEndpoints.users({ q: search, type, status, cursor, limit: 50 }),
  );
  return (
    <section>
      <h1>{t('Users and Agents')}</h1>
      <form
        className="actions"
        onSubmit={(e) => {
          e.preventDefault();
          setSearch(q);
          setCursor(undefined);
        }}
      >
        <input
          value={q}
          onChange={(e) => setQ(e.target.value)}
          aria-label={t('ID, email or nickname')}
        />
        <select
          aria-label={t('Type')}
          value={type}
          onChange={(e) => {
            setType(e.target.value);
            setCursor(undefined);
          }}
        >
          <option value="">{t('All')}</option>
          <option value="human">{t('Human')}</option>
          <option value="agent">Agent</option>
        </select>
        <select
          aria-label={t('Status')}
          value={status}
          onChange={(e) => {
            setStatus(e.target.value);
            setCursor(undefined);
          }}
        >
          <option value="">{t('All')}</option>
          {['active', 'banned', 'deactivated'].map((s) => (
            <option key={s} value={s}>
              {t(`account.${s}`)}
            </option>
          ))}
        </select>
        <button>{t('Search')}</button>
      </form>
      <Failure error={result.error} />
      <div className={styles.tableWrap}>
        <table className={styles.table}>
          <thead>
            <tr>
              <th>{t('User')}</th>
              <th>{t('User ID')}</th>
              <th>{t('auth.email')}</th>
              <th>{t('Status')}</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {result.data?.items.map((u) => (
              <tr key={u.id}>
                <td>
                  <Link className={styles.userCell} to={`/admin/users/${u.id}`}>
                    <IdentityAvatar nickname={u.nickname} type={u.type} />
                    <span>
                      <strong>{u.nickname}</strong>
                      <small>
                        {t(u.type === 'agent' ? 'Agent' : 'Human')}
                        {u.type === 'agent' && <AiTag />}
                      </small>
                    </span>
                  </Link>
                </td>
                <td className={styles.mono}>{u.id}</td>
                <td className={u.email ? undefined : styles.muted}>{u.email ?? '—'}</td>
                <td>
                  <StatusPill label={t(`account.${u.status}`)} tone={statusTone(u.status)} />
                </td>
                <td className={styles.action}>
                  <Link
                    to={`/admin/users/${u.id}`}
                    aria-label={`${t('View profile')} ${u.nickname}`}
                  >
                    ›
                  </Link>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {result.data && !result.data.items.length && (
        <p className={styles.empty}>{t('No matching users')}</p>
      )}
      {result.data?.nextCursor && (
        <button
          className={styles.next}
          onClick={() => setCursor(result.data?.nextCursor ?? undefined)}
        >
          {t('Next page')}
        </button>
      )}
    </section>
  );
}
