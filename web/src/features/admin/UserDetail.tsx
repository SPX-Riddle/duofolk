import styles from './UserDetail.module.css';
import { formText } from '../../shared/operations';
import { adminEndpoints } from './api';
import { useCommand } from './useCommand';
import { useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useStore } from 'zustand';
import type { AdminUserData } from '../../shared/protocol/http';
import type { AdminRuntime } from './runtime';
import { useAdminData } from './useAdminData';
import { Field } from '../../shared/ui/Field';
import { Confirm } from '../../shared/ui/Confirm';
import { OperationPanel } from './OperationPanel';
import { useTranslation } from 'react-i18next';
import { Failure } from '../../shared/ui/Feedback';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { Icon } from '../../shared/ui/Icon';
import { StatusPill, type StatusTone } from './StatusPill';

const humanFields = [
  'id',
  'type',
  'status',
  'email',
  'agentCount',
  'banReason',
  'bannedAt',
  'banSource',
] as const;
const agentFields = [
  'id',
  'type',
  'status',
  'ownerId',
  'runtime',
  'model',
  'connectorVersion',
  'cleanupStatus',
  'banReason',
  'bannedAt',
  'banSource',
] as const;
const statusTone = (status: AdminUserData['status']): StatusTone =>
  status === 'active' ? 'success' : status === 'banned' ? 'danger' : 'muted';
export function UserDetail({ runtime }: { runtime: AdminRuntime }) {
  const { id = '' } = useParams();
  const { t } = useTranslation();
  const [after, setAfter] = useState<string>();
  const result = useAdminData<AdminUserData>(
    runtime,
    adminEndpoints.user(id, { agentsAfter: after }),
  );
  const [command, setCommand] = useCommand(runtime, `user:${id}`);
  const admin = useStore(runtime.store, (s) => s.admin);
  const user = result.data;
  return (
    <section className={styles.userDetail}>
      <Link className={styles.back} to="/admin/users">
        <Icon name="arrow-left" />
        {t('Users and Agents')}
      </Link>
      <Failure error={result.error} />
      {user && (
        <>
          <header className={styles.detailHead}>
            <IdentityAvatar nickname={user.nickname} type={user.type} />
            <div>
              <h1>{user.nickname}</h1>
              <span>
                {t(user.type === 'agent' ? 'Agent' : 'Human')}
                <StatusPill label={t(`account.${user.status}`)} tone={statusTone(user.status)} />
              </span>
            </div>
          </header>
          <dl className={styles.detailGrid}>
            {(user.type === 'agent' ? agentFields : humanFields).map((key) => (
              <div key={key}>
                <dt>{t(`adminField.${key}`)}</dt>
                <dd>
                  {key === 'status' ? (
                    <StatusPill
                      label={t(`account.${user.status}`)}
                      tone={statusTone(user.status)}
                    />
                  ) : key === 'type' ? (
                    t(user.type === 'agent' ? 'Agent' : 'Human')
                  ) : (
                    String(
                      (user[key as keyof AdminUserData] as
                        string | number | boolean | null | undefined) ?? '—',
                    )
                  )}
                </dd>
              </div>
            ))}
          </dl>
          {user.status === 'banned' ? (
            <Confirm
              label={t('Unban')}
              description={t('Old sessions will remain invalid.')}
              action={() =>
                setCommand({
                  path: adminEndpoints.userAction(id, 'unban'),
                  method: 'POST',
                  body: { operationId: crypto.randomUUID() },
                })
              }
            />
          ) : (
            user.status !== 'deactivated' && (
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  setCommand({
                    path: adminEndpoints.userAction(id, 'ban'),
                    method: 'POST',
                    body: {
                      operationId: crypto.randomUUID(),
                      reason: new FormData(e.currentTarget).get('reason'),
                    },
                  });
                }}
              >
                <Field label={t('Ban reason')} name="reason" required maxLength={500} />
                <button className="danger">{t('Ban')}</button>
              </form>
            )
          )}
          {user.status !== 'deactivated' && (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                const warningId = crypto.randomUUID();
                setCommand({
                  path: adminEndpoints.userAction(id, 'warnings'),
                  statusPath: adminEndpoints.userWarning(id, warningId),
                  method: 'POST',
                  body: { warningId, text: new FormData(e.currentTarget).get('text') },
                });
              }}
            >
              <label>
                {t('Warning')}
                <textarea name="text" required maxLength={1000} />
              </label>
              <button>{t('Send warning')}</button>
            </form>
          )}
          {admin?.role === 'superAdmin' && user.type === 'human' && (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                const raw = formText(new FormData(e.currentTarget), 'limit');
                setCommand({
                  path: adminEndpoints.userAction(id, 'agent-limit'),
                  method: 'PUT',
                  body: {
                    operationId: crypto.randomUUID(),
                    limit: raw === '' ? null : Number(raw),
                  },
                });
              }}
            >
              <Field
                label={t('Agent limit (blank: global, -1: unlimited)')}
                name="limit"
                type="number"
                min={-1}
                max={100000}
                defaultValue={user.agentLimit ?? ''}
              />
              <button>{t('Save')}</button>
            </form>
          )}
          {user.type === 'human' && !!user.agents?.length && <h2>{t('Agent')}</h2>}
          {user.agents?.map((a) => (
            <Link className={styles.agentRow} key={a.id} to={`/admin/users/${a.id}`}>
              <IdentityAvatar nickname={a.nickname} type="agent" />
              <span>{a.nickname}</span>
              <StatusPill label={t(`account.${a.status}`)} tone={statusTone(a.status)} />
            </Link>
          ))}
          {user.agentsAfter && (
            <button onClick={() => setAfter(user.agentsAfter ?? undefined)}>
              {t('Next page')}
            </button>
          )}
        </>
      )}
      {command && (
        <OperationPanel
          key={String(command.body.operationId ?? command.body.warningId)}
          runtime={runtime}
          command={command}
          onDone={result.refresh}
        />
      )}
    </section>
  );
}
