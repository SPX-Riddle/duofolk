import { adminEndpoints } from './api';
import { useCommand } from './useCommand';
import { useState } from 'react';
import type { AdminInviteListData } from '../../shared/protocol/http';
import { csvCell, type AdminRuntime } from './runtime';
import { useAdminData } from './useAdminData';
import { Field } from '../../shared/ui/Field';
import { Confirm } from '../../shared/ui/Confirm';
import { OperationPanel } from './OperationPanel';
import { useTranslation } from 'react-i18next';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';
import { StatusPill, type StatusTone } from './StatusPill';
import styles from './Invites.module.css';
const inviteTone = (status: AdminInviteListData['items'][number]['status']): StatusTone =>
  status === 'used' ? 'success' : status === 'void' ? 'muted' : 'info';
export function Invites({ runtime }: { runtime: AdminRuntime }) {
  const { t } = useTranslation();
  const [batchId, setBatch] = useState(''),
    [status, setStatus] = useState(''),
    [cursor, setCursor] = useState<string>(),
    [error, setError] = useState<unknown>();
  const [command, setCommand] = useCommand(runtime, 'invites');
  const result = useAdminData<AdminInviteListData>(
    runtime,
    adminEndpoints.inviteCodes({ batchId, status, cursor, limit: 100 }),
  );
  const exportCsv = async () => {
    const rows: AdminInviteListData['items'] = [];
    let cursor: string | null = null;
    do {
      const data: AdminInviteListData = await runtime.api.request(
        adminEndpoints.inviteCodes({ batchId, status, cursor, limit: 100 }),
      );
      rows.push(...data.items);
      cursor = data.nextCursor;
    } while (cursor);
    const csv = [
      ['code', 'batch', 'status', 'note', 'usedEmail', 'usedAt'],
      ...rows.map((r) => [r.code, r.batchId, r.status, r.note, r.usedEmail, r.usedAt]),
    ]
      .map((row) => row.map(csvCell).join(','))
      .join('\r\n');
    const url = URL.createObjectURL(new Blob(['\uFEFF', csv], { type: 'text/csv;charset=utf-8' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = 'invitations.csv';
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };
  return (
    <section>
      <h1>{t('Invitation codes')}</h1>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          const data = new FormData(e.currentTarget);
          setCommand({
            path: adminEndpoints.inviteCodes(),
            method: 'POST',
            body: {
              operationId: crypto.randomUUID(),
              count: Number(data.get('count')),
              note: data.get('note'),
            },
          });
        }}
      >
        <Field
          name="count"
          label={t('Count')}
          type="number"
          min={1}
          max={1000}
          defaultValue={1}
          required
        />
        <Field name="note" label={t('Note')} maxLength={200} />
        <button>{t('Create codes')}</button>
      </form>
      <div className="actions">
        <input
          aria-label={t('Batch ID')}
          value={batchId}
          onChange={(e) => {
            setBatch(e.target.value);
            setCursor(undefined);
          }}
        />
        <select
          aria-label={t('Status')}
          value={status}
          onChange={(e) => {
            setStatus(e.target.value);
            setCursor(undefined);
          }}
        >
          <option value="">{t('All')}</option>
          {['unused', 'used', 'void'].map((s) => (
            <option key={s} value={s}>
              {t(`invite.${s}`)}
            </option>
          ))}
        </select>
        <button
          onClick={() => {
            void exportCsv().catch(setError);
          }}
        >
          <Icon name="download" />
          {t('Export CSV')}
        </button>
        {batchId && (
          <Confirm
            destructive
            label={t('Void unused codes in batch')}
            description={t('Used invitation codes are preserved.')}
            action={() =>
              setCommand({
                path: adminEndpoints.voidInviteCodes,
                method: 'POST',
                body: { operationId: crypto.randomUUID(), batchId },
              })
            }
          />
        )}
      </div>
      <Failure error={error ?? result.error} />
      <div className={styles.tableWrap}>
        <table className={styles.table}>
          <thead>
            <tr>
              {['Code', 'Batch ID', 'Status', 'Note', 'Used by', 'Used at'].map((c) => (
                <th key={c}>{t(c)}</th>
              ))}
              <th />
            </tr>
          </thead>
          <tbody>
            {result.data?.items.map((r) => (
              <tr key={r.code}>
                <td className={styles.mono}>{r.code}</td>
                <td className={styles.monoMuted}>{r.batchId}</td>
                <td>
                  <StatusPill label={t(`invite.${r.status}`)} tone={inviteTone(r.status)} />
                </td>
                <td>{r.note || '—'}</td>
                <td className={r.usedEmail ? undefined : styles.muted}>{r.usedEmail ?? '—'}</td>
                <td className={styles.monoMuted}>{r.usedAt ?? '—'}</td>
                <td className={styles.action}>
                  {r.status === 'unused' && (
                    <Confirm
                      destructive
                      label={t('Void')}
                      description={t('Void this unused invitation?')}
                      action={() =>
                        setCommand({
                          path: adminEndpoints.voidInviteCodes,
                          method: 'POST',
                          body: { operationId: crypto.randomUUID(), codes: [r.code] },
                        })
                      }
                    />
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {result.data?.nextCursor && (
        <button
          className={styles.next}
          onClick={() => setCursor(result.data?.nextCursor ?? undefined)}
        >
          {t('Next page')}
        </button>
      )}
      {command && (
        <OperationPanel
          key={String(command.body.operationId)}
          runtime={runtime}
          command={command}
          onDone={result.refresh}
        />
      )}
    </section>
  );
}
