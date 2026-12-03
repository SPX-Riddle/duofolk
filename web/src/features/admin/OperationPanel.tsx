import { adminEndpoints } from './api';
import { intervals } from '../../shared/intervals';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { AdminOperationData } from '../../shared/protocol/http';
import { Failure } from '../../shared/ui/Feedback';
import type { AdminRuntime } from './runtime';
export type AdminCommand = {
  path: string;
  method: string;
  body: Record<string, unknown>;
  statusPath?: string;
};
export function OperationPanel({
  runtime,
  command,
  onDone,
}: {
  runtime: AdminRuntime;
  command: AdminCommand;
  onDone: () => void;
}) {
  const { t } = useTranslation();
  const [result, setResult] = useState<AdminOperationData>(),
    [error, setError] = useState<unknown>(),
    [busy, setBusy] = useState(false);
  const generation = runtime.scope.generation;
  const send = async () => {
    setBusy(true);
    setError(undefined);
    try {
      const data = await runtime.api.request<AdminOperationData>(command.path, {
        method: command.method,
        body: command.body,
      });
      setResult((old) => (old?.status === 'completed' ? old : data));
      if (data.status === 'completed') onDone();
    } catch (error) {
      setError(error);
    } finally {
      setBusy(false);
    }
  };
  useEffect(() => {
    let active = true;
    queueMicrotask(() => {
      if (active) void send();
    });
    return () => {
      active = false;
    };
    // Only a new command starts an operation; send reads the current props at that moment.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [command]);
  useEffect(() => {
    const timer = setInterval(() => {
      if (
        document.visibilityState !== 'visible' ||
        !runtime.scope.current(generation) ||
        result?.status === 'completed' ||
        result?.status === 'failed'
      )
        return;
      const path = command.statusPath ?? adminEndpoints.operation(String(command.body.operationId));
      void runtime.api
        .request<AdminOperationData>(path)
        .then((data) => {
          setResult((old) => (old?.status === 'completed' ? old : data));
          setError(undefined);
          if (data.status === 'completed') onDone();
        })
        .catch(setError);
    }, intervals.operationPoll);
    return () => clearInterval(timer);
  }, [runtime, generation, command, result?.status, onDone]);
  return (
    <section className="panel" aria-label={t('Operation status')}>
      <p role="status">{t(`operation.${result?.status ?? 'pending'}`)}</p>
      <Failure error={error} />
      {result?.errorCode && <p>{t(`errors.${result.errorCode}`)}</p>}
      {(error || result?.retryRequired) && (
        <button
          disabled={busy}
          onClick={() => {
            void send();
          }}
        >
          {t('Retry the same operation')}
        </button>
      )}
    </section>
  );
}
