import styles from './IdentitySwitcher.module.css';
import { AiTag } from '../shared/ui/AiTag';
import { cx } from '../shared/cx';
import { endpoints } from '../shared/endpoints';
import { useEffect, useRef, useState, type KeyboardEvent } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from './context';
import { useProfile, useResource } from '../shared/resource';
import { query } from '../shared/operations';
import { runtimeNames } from '../shared/runtimes';
import type { AgentsListData, AgentsRuntimesData } from '../shared/protocol/http';
import { IdentityAvatar } from '../shared/ui/IdentityAvatar';
import { Icon } from '../shared/ui/Icon';
import { useDisplayName } from '../shared/displayName';

type Agent = AgentsListData[number];
type Self = { nickname: string; avatarUrl?: string | null };

function AgentOptionAvatar({ agent }: { agent: Agent }) {
  const profile = useProfile(agent.id);
  return <IdentityAvatar nickname={agent.nickname} avatarUrl={profile?.avatarUrl} type="agent" />;
}

function Portrait({ agent, self }: { agent?: Agent; self: Self }) {
  // The Agent list carries no avatar; the store has it when the room's member list did.
  const profile = useProfile(agent?.id);
  return (
    <span className={cx(styles.viewPortrait, agent ? styles.agentView : '')}>
      <IdentityAvatar
        nickname={agent?.nickname ?? self.nickname}
        avatarUrl={agent ? profile?.avatarUrl : self.avatarUrl}
        type={agent ? 'agent' : 'human'}
      />
      <span className={styles.viewBadge} aria-hidden="true">
        <Icon name="switch" />
      </span>
    </span>
  );
}

/** Switches between the owner's own view and a read-only view of one of their Agents. */
export function IdentitySwitcher() {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const user = useStore(runtime.scope.store, (state) => state.user);
  const [params] = useSearchParams();
  const current = params.get('asAgent');
  const navigate = useNavigate();
  const agents = useResource<AgentsListData>(endpoints.agents.list);
  const nameOf = useDisplayName();
  const [open, setOpen] = useState(false);
  const [search, setSearch] = useState('');
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const options = agents.data?.filter((agent) => agent.status !== 'deactivated') ?? [];
  const runs = useResource<AgentsRuntimesData>(
    open && options.length
      ? endpoints.agents.runtimes({ agentIds: options.map((agent) => agent.id).join(',') })
      : null,
  );
  const selected = agents.data?.find((agent) => agent.id === current);
  const self: Self = { nickname: user?.nickname ?? 'D', avatarUrl: user?.avatarUrl };
  const currentName = selected ? nameOf(selected) : self.nickname;
  const dismiss = (restoreFocus: boolean) => {
    setOpen(false);
    setSearch('');
    if (restoreFocus) trigger.current?.focus();
  };
  const choose = (id?: string) => {
    dismiss(true);
    void navigate(id ? `/chat${query({ asAgent: id })}` : '/chat');
  };
  useEffect(() => {
    if (!open) return;
    const outside = (event: PointerEvent) => {
      if (!root.current?.contains(event.target as Node)) {
        setOpen(false);
        setSearch('');
      }
    };
    const escape = (event: globalThis.KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      setOpen(false);
      setSearch('');
      trigger.current?.focus();
    };
    document.addEventListener('pointerdown', outside);
    document.addEventListener('keydown', escape);
    const frame = requestAnimationFrame(() =>
      root.current
        ?.querySelector<HTMLButtonElement>('button[data-identity][aria-pressed="true"]')
        ?.focus(),
    );
    return () => {
      cancelAnimationFrame(frame);
      document.removeEventListener('pointerdown', outside);
      document.removeEventListener('keydown', escape);
    };
  }, [open]);
  const status = (agent: Agent) => {
    if (agent.status !== 'active') return { online: false, text: t(`account.${agent.status}`) };
    const run = runs.isError ? undefined : runs.data?.find((value) => value.agentId === agent.id);
    if (!run) return { online: false, text: t('Status unavailable') };
    return { online: run.online, text: t(run.online ? 'Online' : 'Offline') };
  };
  const visible = options.filter((agent) =>
    `${nameOf(agent)} ${agent.nickname}`.toLowerCase().includes(search.trim().toLowerCase()),
  );
  const moveFocus = (event: KeyboardEvent<HTMLElement>) => {
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
    if (event.target instanceof HTMLInputElement) return;
    const buttons = [
      ...event.currentTarget.querySelectorAll<HTMLButtonElement>(
        'button[data-identity]:not(:disabled)',
      ),
    ];
    const index = buttons.indexOf(document.activeElement as HTMLButtonElement);
    const step = event.key === 'ArrowDown' ? 1 : -1;
    const next =
      event.key === 'Home'
        ? 0
        : event.key === 'End'
          ? buttons.length - 1
          : (index + step + buttons.length) % buttons.length;
    event.preventDefault();
    buttons[next]?.focus();
  };
  return (
    <div ref={root} className={cx(styles.mobileIdentitySwitcher, styles.viewSwitcher)}>
      <button
        ref={trigger}
        type="button"
        className={styles.viewTrigger}
        aria-label={t('Switch view, currently {{name}}', { name: currentName })}
        aria-expanded={open}
        aria-haspopup="dialog"
        title={currentName}
        onClick={() => (open ? dismiss(true) : setOpen(true))}
      >
        <Portrait agent={selected} self={self} />
        <span className={styles.viewName}>{currentName}</span>
        <Icon name="chevron-down" className={styles.viewChevron} />
      </button>
      {open && (
        // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions -- keyboard handling for the dialog or window splitter that contains the focus
        <section
          className={styles.viewMenu}
          role="dialog"
          aria-label={t('Switch view')}
          onKeyDown={moveFocus}
        >
          <header className={styles.viewMenuHead}>
            <h2>{t('Switch view')}</h2>
            <button type="button" aria-label={t('Close view picker')} onClick={() => dismiss(true)}>
              <Icon name="close" />
            </button>
          </header>
          <button
            type="button"
            data-identity
            className={styles.viewOption}
            aria-pressed={!current}
            onClick={() => choose()}
          >
            <IdentityAvatar nickname={self.nickname} avatarUrl={self.avatarUrl} />
            <span className={styles.viewInfo}>
              <span className={styles.viewTitle}>
                <span className={styles.viewOptionName}>{self.nickname}</span>
                <span className={styles.selfTag}>{t('You')}</span>
              </span>
              <small>{t('My chats and contacts')}</small>
            </span>
            <span className={styles.viewCheck}>{!current && <Icon name="check" />}</span>
          </button>
          <div className={styles.viewGroupLabel}>
            <span>{t('nav.agents')}</span>
            <span>{options.length}</span>
          </div>
          {options.length > 5 && (
            <label className={styles.viewSearch}>
              <Icon name="search" />
              <input
                value={search}
                onChange={(event) => setSearch(event.target.value)}
                aria-label={t('Search agents')}
                placeholder={t('Search agents')}
              />
            </label>
          )}
          <div className={styles.viewAgentList}>
            {visible.map((agent) => {
              const state = status(agent);
              return (
                <button
                  type="button"
                  data-identity
                  key={agent.id}
                  className={styles.viewOption}
                  disabled={agent.status !== 'active'}
                  aria-pressed={current === agent.id}
                  onClick={() => choose(agent.id)}
                >
                  <AgentOptionAvatar agent={agent} />
                  <span className={styles.viewInfo}>
                    <span className={styles.viewTitle}>
                      <span className={styles.viewOptionName}>{nameOf(agent)}</span>
                      <AiTag />
                    </span>
                    <small className={state.online ? 'online' : undefined}>
                      <span className={styles.viewDot} aria-hidden="true" />
                      {state.text}
                      <span aria-hidden="true">·</span>
                      {runtimeNames[agent.runtime] ?? agent.runtime}
                    </small>
                  </span>
                  <span className={styles.viewCheck}>
                    {current === agent.id && <Icon name="check" />}
                  </span>
                </button>
              );
            })}
          </div>
          {agents.isError && <p className={styles.viewEmpty}>{t('agents.refreshHint')}</p>}
          {agents.isSuccess && !visible.length && (
            <p className={styles.viewEmpty}>{t('No agents available')}</p>
          )}
        </section>
      )}
    </div>
  );
}
