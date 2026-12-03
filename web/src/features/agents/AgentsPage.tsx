import styles from './AgentsPage.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { intervals } from '../../shared/intervals';
import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import type { AgentsListData, AgentsRuntimesData } from '../../shared/protocol/http';
import { useResource } from '../../shared/resource';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';
import { Toast } from '../../shared/ui/Toast';
import { OnboardingGuide, type GuideTarget } from './OnboardingGuide';
import { AgentCard } from './AgentCard';
import type { AgentProfile } from './shared';

export default function AgentsPage() {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const generation = useStore(runtime.scope.store, (state) => state.generation);
  const list = useResource<AgentsListData>(endpoints.agents.list);
  const [guideTarget, setGuideTarget] = useState<GuideTarget>();
  const [error, setError] = useState<unknown>();
  const [refreshVersion, setRefreshVersion] = useState(0);
  const runtimes = useQuery({
    queryKey: [generation, 'runtimes', list.data?.map((a) => a.id).join(','), refreshVersion],
    enabled: !!list.data?.length,
    queryFn: () =>
      runtime.api.request<AgentsRuntimesData>(
        endpoints.agents.runtimes({ agentIds: list.data?.map((a) => a.id).join(',') }),
      ),
    refetchInterval: intervals.poll,
  });
  const refresh = () => {
    setRefreshVersion((value) => value + 1);
    // The runtimes query above keys on the version; only the Agent list is refetched here.
    void runtime.invalidate(endpoints.agents.list);
  };
  const saved = (profile: AgentProfile) => {
    runtime.queries.setQueryData([generation, endpoints.users.get(profile.id)], profile);
    runtime.chat.remember(profile);
    void runtime.invalidate(endpoints.agents.list, endpoints.friends(), endpoints.friendRequests());
  };
  const openGuide = (target: GuideTarget) => setGuideTarget(target);
  const active = useMemo(
    () => (list.data ?? []).filter((agent) => agent.status !== 'deactivated'),
    [list.data],
  );
  const archived = useMemo(
    () => (list.data ?? []).filter((agent) => agent.status === 'deactivated'),
    [list.data],
  );
  return (
    <main className={cx('page', styles.agentsPage)}>
      <header className={styles.agentsPageHead}>
        <div>
          <h1>{t('nav.agents')}</h1>
          <p>{t('agents.subtitle')}</p>
        </div>
        <div className={styles.agentsPageActions}>
          <button className="primary" type="button" onClick={() => openGuide({})}>
            <Icon name="plus" />
            {t('Connect an Agent')}
          </button>
        </div>
      </header>
      <Failure error={error ?? list.error ?? runtimes.error} />
      {list.isLoading && <p className="center-state">{t('app.loading')}</p>}
      {list.isSuccess && active.length === 0 && archived.length === 0 && (
        <section className={styles.agentEmpty}>
          <span className={styles.agentEmptyIcon}>✦</span>
          <h2>{t('No Agents yet')}</h2>
          <p>{t('Connect your first Agent to start chatting.')}</p>
        </section>
      )}
      {active.length > 0 && (
        <div className={styles.agentManagementGrid}>
          {active.map((item) => (
            <AgentCard
              key={item.id}
              item={item}
              runtime={
                runtimes.isError
                  ? undefined
                  : runtimes.data?.find((value) => value.agentId === item.id)
              }
              onReconnect={() =>
                openGuide({
                  agentId: item.id,
                  nickname: item.nickname,
                })
              }
              onRefresh={refresh}
              onSaved={saved}
              onError={setError}
            />
          ))}
        </div>
      )}
      {archived.length > 0 && (
        <details className={styles.agentArchive}>
          <summary>
            {t('Deactivated Agent')} <span>{archived.length}</span>
          </summary>
          <p>{t('Deactivated archive hint')}</p>
          <div className={styles.agentManagementGrid}>
            {archived.map((item) => (
              <AgentCard
                key={item.id}
                item={item}
                archived
                runtime={
                  runtimes.isError
                    ? undefined
                    : runtimes.data?.find((value) => value.agentId === item.id)
                }
                onReconnect={() =>
                  openGuide({
                    agentId: item.id,
                    nickname: item.nickname,
                  })
                }
                onRefresh={refresh}
                onSaved={saved}
                onError={setError}
              />
            ))}
          </div>
        </details>
      )}
      {guideTarget && (
        <OnboardingGuide
          key={guideTarget.agentId ?? 'new'}
          target={guideTarget}
          onClose={() => setGuideTarget(undefined)}
        />
      )}
      {Boolean(error) && (
        <Toast
          message={String(t('Operation failed'))}
          kind="error"
          onClose={() => setError(undefined)}
        />
      )}
    </main>
  );
}
