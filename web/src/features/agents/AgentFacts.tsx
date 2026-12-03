import styles from './AgentFacts.module.css';
import { useTranslation } from 'react-i18next';
import type { AgentsListData, AgentsRuntimesData } from '../../shared/protocol/http';
import { runtimeNames } from '../../shared/runtimes';
import { CopyButton } from './CopyButton';
import type { AgentProfile } from './shared';

/** The four identity and runtime facts shown on each Agent card. */
export function AgentFacts({
  item,
  current,
  runtime,
  onError,
}: {
  item: AgentsListData[number];
  current: AgentProfile;
  runtime?: AgentsRuntimesData[number];
  onError: (e: unknown) => void;
}) {
  const { t } = useTranslation();
  const runtimeStatus = runtime?.runtimeStatus;
  return (
    <dl className={styles.agentFacts}>
      <div>
        <dt>{t('User ID')}</dt>
        <dd>
          {current.id}
          <CopyButton value={current.id} label={t('Copy user ID')} onError={onError} />
        </dd>
      </div>
      <div>
        <dt>{t('Tool')}</dt>
        <dd>{runtimeNames[item.runtime] ?? item.runtime}</dd>
      </div>
      <div>
        <dt>{t('Model')}</dt>
        <dd>{runtimeStatus?.model || '—'}</dd>
      </div>
      <div>
        <dt>{t('Runtime')}</dt>
        <dd>{runtimeStatus ? t(`runtime.${runtimeStatus.state}`) : t('Status unavailable')}</dd>
      </div>
    </dl>
  );
}
