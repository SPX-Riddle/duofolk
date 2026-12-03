import styles from './Workspace.module.css';
import { AiTag } from '../shared/ui/AiTag';
import { cx } from '../shared/cx';
import { endpoints } from '../shared/endpoints';
import { intervals } from '../shared/intervals';
import {
  useCallback,
  useEffect,
  useId,
  useRef,
  useState,
  type KeyboardEvent,
  type RefObject,
} from 'react';
import { Link, NavLink, Outlet, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { useStore } from 'zustand';
import { useTranslation } from 'react-i18next';
import { useRuntime } from './context';
import { productName } from '../config';
import { errorText, setLanguage } from '../shared/i18n';
import { Icon } from '../shared/ui/Icon';
import { IdentitySwitcher } from './IdentitySwitcher';
import { usePagedResource, useProfile, useResource } from '../shared/resource';
import type { AgentsListData, AuthMeData, FriendRequestsListData } from '../shared/protocol/http';
import { IdentityAvatar } from '../shared/ui/IdentityAvatar';
import { useDisplayName } from '../shared/displayName';
import { AnchoredPopover } from '../shared/ui/AnchoredPopover';
import { FlyoutMenu } from '../shared/ui/FlyoutMenu';
import { Failure } from '../shared/ui/Feedback';
import { reloadForUpgrade } from './upgrade';

const languages = [
  ['zh-CN', '简体中文'],
  ['en', 'English'],
] as const;

function AccountAgentChoice({
  agent,
  active,
  onChoose,
  label,
}: {
  agent: AgentsListData[number];
  active: boolean;
  onChoose: () => void;
  label: string;
}) {
  const profile = useProfile(agent.id);
  const nameOf = useDisplayName();
  const displayName = nameOf(agent);
  return (
    <button
      type="button"
      role="menuitemradio"
      aria-checked={active}
      className={cx(styles.accountChoice, active && styles.accountChoiceActive)}
      onClick={onChoose}
    >
      <IdentityAvatar type="agent" nickname={displayName} avatarUrl={profile?.avatarUrl} />
      <span>
        <strong>
          {displayName} <AiTag />
        </strong>
        <small>{label}</small>
      </span>
      {active && <Icon name="check" />}
    </button>
  );
}

function AccountMenu({
  anchor,
  user,
  self,
  agents,
  currentAgentId,
  busy,
  onClose,
  onLogout,
}: {
  anchor: RefObject<HTMLElement | null>;
  user: { id: string; nickname: string; avatarUrl?: string | null };
  self?: AuthMeData;
  agents: AgentsListData;
  currentAgentId?: string;
  busy: boolean;
  onClose: () => void;
  onLogout: () => void;
}) {
  const { t, i18n } = useTranslation();
  const navigate = useNavigate();
  const [languageOpen, setLanguageOpen] = useState(false);
  const languageTrigger = useRef<HTMLButtonElement>(null);
  const languageId = useId();
  const closeLanguage = useCallback(() => setLanguageOpen(false), []);
  const language = languages.find(([value]) => value === i18n.language) ?? languages[0];
  const options = agents.filter((agent) => agent.status !== 'deactivated');
  const choose = (agentId?: string) => {
    onClose();
    void navigate(agentId ? `/chat?asAgent=${encodeURIComponent(agentId)}` : '/chat');
  };
  const moveFocus = (event: KeyboardEvent<HTMLDivElement>) => {
    if (event.key === 'Escape' && languageOpen) {
      // Escape leaves the language flyout first; the next one closes the menu.
      event.preventDefault();
      event.stopPropagation();
      closeLanguage();
      languageTrigger.current?.focus();
      return;
    }
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
    // An open flyout's items are reached from its own trigger, not by cycling the menu.
    const items = [
      ...event.currentTarget.querySelectorAll<HTMLElement>(
        '[role="menuitem"]:not(:disabled), [role="menuitemradio"]:not(:disabled)',
      ),
    ].filter((item) => item.closest('[role="menu"]') === event.currentTarget);
    if (!items.length) return;
    event.preventDefault();
    const index = items.indexOf(document.activeElement as HTMLElement);
    const next =
      event.key === 'Home'
        ? 0
        : event.key === 'End'
          ? items.length - 1
          : (index + (event.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length;
    items[next]?.focus();
  };
  return (
    <AnchoredPopover
      anchor={anchor}
      label={t('Account menu')}
      role="menu"
      onClose={onClose}
      onKeyDown={moveFocus}
    >
      <div className={styles.accountPanel}>
        <header className={styles.accountPanelHead}>
          <IdentityAvatar nickname={user.nickname} avatarUrl={user.avatarUrl} />
          <span>
            <strong>{user.nickname}</strong>
            {self?.email && <small>{self.email}</small>}
            <small className={styles.accountPanelId}>
              {t('User ID')} · {user.id}
            </small>
          </span>
        </header>
        <p className={styles.accountSection}>{t('Switch view')}</p>
        <button
          type="button"
          role="menuitemradio"
          aria-checked={!currentAgentId}
          className={cx(styles.accountChoice, !currentAgentId && styles.accountChoiceActive)}
          onClick={() => choose()}
        >
          <IdentityAvatar nickname={user.nickname} avatarUrl={user.avatarUrl} />
          <span>
            <strong>
              {user.nickname} <span className={styles.accountPill}>{t('You')}</span>
            </strong>
            <small>{t('My chats and contacts')}</small>
          </span>
          {!currentAgentId && <Icon name="check" />}
        </button>
        <p className={styles.accountSection}>
          {t('nav.agents')} · {options.length}
        </p>
        <div className={styles.accountAgents}>
          {options.map((agent) => {
            const active = currentAgentId === agent.id;
            return (
              <AccountAgentChoice
                key={agent.id}
                agent={agent}
                active={active}
                onChoose={() => choose(agent.id)}
                label={t('Agent view')}
              />
            );
          })}
          {!options.length && (
            <div className={styles.accountEmpty}>
              <span>{t('No agents available')}</span>
              <Link role="menuitem" to="/agents" onClick={onClose}>
                <Icon name="plus" />
                {t('Connect an Agent')}
              </Link>
            </div>
          )}
        </div>
        <span className={styles.accountDivider} />
        <Link role="menuitem" to="/settings" className={styles.accountItem} onClick={onClose}>
          <Icon name="profile" />
          {t('nav.settings')}
        </Link>
        <button
          ref={languageTrigger}
          type="button"
          role="menuitem"
          aria-haspopup="menu"
          aria-expanded={languageOpen}
          aria-controls={languageOpen ? languageId : undefined}
          className={styles.accountItem}
          onClick={() => setLanguageOpen((value) => !value)}
          onKeyDown={(event) => {
            if (event.key !== 'ArrowRight') return;
            event.preventDefault();
            setLanguageOpen(true);
          }}
        >
          <Icon name="globe" />
          {t('app.language')}
          <span className={styles.accountValue}>
            {language[1]}
            <Icon name="chevron-right" />
          </span>
        </button>
        {languageOpen && (
          <FlyoutMenu
            id={languageId}
            anchor={languageTrigger}
            label={t('app.language')}
            onClose={closeLanguage}
          >
            {languages.map(([value, label]) => (
              <button
                key={value}
                type="button"
                role="menuitemradio"
                aria-checked={i18n.language === value}
                onClick={() => {
                  void setLanguage(value, true);
                  onClose();
                }}
              >
                {label}
                {i18n.language === value && <Icon name="check" />}
              </button>
            ))}
          </FlyoutMenu>
        )}
        <span className={styles.accountDivider} />
        <button
          type="button"
          role="menuitem"
          className={cx(styles.accountItem, styles.accountDanger)}
          disabled={busy}
          onClick={onLogout}
        >
          <Icon name="logout" />
          {t('auth.logout')}
        </button>
      </div>
    </AnchoredPopover>
  );
}

export function Workspace() {
  const runtime = useRuntime();
  const user = useStore(runtime.scope.store, (state) => state.user);
  const { connection, updateAvailable } = useStore(runtime.ui);
  const { t } = useTranslation();
  const location = useLocation();
  const [params] = useSearchParams();
  const viewedAgent = params.get('asAgent') ?? undefined;
  const [accountOpen, setAccountOpen] = useState(false);
  const accountQueryOpen = accountOpen || Boolean(viewedAgent);
  const agents = useResource<AgentsListData>(
    accountQueryOpen ? endpoints.agents.list : null,
    true,
    viewedAgent ? intervals.poll : undefined,
  );
  const identity = agents.data?.find((agent) => agent.id === viewedAgent);
  const identityProfile = useProfile(viewedAgent);
  const nameOf = useDisplayName();
  const unread = useStore(runtime.chat.store, (s) =>
    s.conversations.items.reduce((count, room) => count + room.unread, 0),
  );
  // The list defaults to incoming pending requests; badges follow the owner's own view only.
  const pendingRequests = usePagedResource<FriendRequestsListData['items'][number]>(
    viewedAgent ? null : endpoints.friendRequests({ limit: 100 }),
  ).data?.items.length;
  const badges: Partial<Record<string, number>> = viewedAgent
    ? {}
    : { chat: unread, contacts: pendingRequests };
  const badge = (page: string) => {
    const count = badges[page];
    return count && !location.pathname.startsWith(`/${page}`) ? (
      <span className={styles.navBadge}>{count > 99 ? '99+' : count}</span>
    ) : null;
  };
  useEffect(() => {
    document.title = `${unread ? `(${unread}) ` : ''}${productName}`;
    return () => {
      document.title = productName;
    };
  }, [unread]);
  useEffect(() => {
    if (connection.status === 'upgrade') reloadForUpgrade();
  }, [connection.status]);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const self = useResource<AuthMeData>(accountOpen ? endpoints.me : null);
  const accountTrigger = useRef<HTMLButtonElement>(null);
  const closeAccount = useCallback(() => setAccountOpen(false), []);
  const logout = async () => {
    setBusy(true);
    setError(null);
    try {
      await runtime.auth.logout();
    } catch (cause) {
      setError(cause);
    } finally {
      setBusy(false);
    }
  };
  const avatarNickname = identity ? nameOf(identity) : (user?.nickname ?? 'D');
  const avatarUrl = viewedAgent ? identityProfile?.avatarUrl : user?.avatarUrl;
  return (
    <div className={cx('workspace', styles.workspace)}>
      <header className={cx('workspace-header', 'topbar', styles.workspaceHeader)}>
        <IdentitySwitcher />
        <Link className="brand" to="/chat">
          <span className="brand-mark" aria-hidden="true">
            d
          </span>
          {productName}
        </Link>
      </header>
      <div className={styles.workspaceBody}>
        <nav className={cx(styles.mainNav, styles.appRail)} aria-label={productName}>
          <Link className={styles.railLogo} to="/chat" aria-label={productName}>
            <span className="brand-mark" aria-hidden="true">
              d
            </span>
          </Link>
          {(['chat', 'contacts', 'agents'] as const).map((page) => (
            <NavLink
              key={page}
              to={
                page === 'agents'
                  ? '/agents'
                  : viewedAgent
                    ? `/${page}?asAgent=${encodeURIComponent(viewedAgent)}`
                    : `/${page}`
              }
            >
              <Icon name={page} />
              <span className={styles.railLabel}>{t(`nav.${page}`)}</span>
              {badge(page)}
            </NavLink>
          ))}
          <span className={styles.railSpacer} />
          <div className={styles.accountDock}>
            <button
              ref={accountTrigger}
              type="button"
              className={styles.accountTrigger}
              aria-label={t('Account menu')}
              aria-haspopup="menu"
              aria-expanded={accountOpen}
              onClick={() => setAccountOpen((value) => !value)}
            >
              <IdentityAvatar
                nickname={avatarNickname}
                avatarUrl={avatarUrl}
                type={viewedAgent ? 'agent' : 'human'}
              />
            </button>
            {accountOpen && user && (
              <AccountMenu
                anchor={accountTrigger}
                user={user}
                self={self.data}
                agents={agents.data ?? []}
                currentAgentId={viewedAgent}
                busy={busy}
                onClose={closeAccount}
                onLogout={() => void logout()}
              />
            )}
          </div>
        </nav>
        <div className={cx('workspace-content', styles.workspaceContent)}>
          {updateAvailable && (
            <div className="notice" role="status">
              {t('app.update')}{' '}
              <button onClick={() => window.location.reload()}>{t('app.refresh')}</button>
            </div>
          )}
          {error != null && (
            <p role="alert" className="error">
              {errorText(error)}
            </p>
          )}
          <div
            className={cx(
              styles.connectionState,
              connection.status === 'ready' ? styles.connected : '',
            )}
            role="status"
            data-connection={connection.status}
          >
            {t(
              `connection.${connection.showReconnecting ? 'reconnecting' : connection.status === 'reconnecting' ? 'connecting' : connection.status}`,
            )}
            {connection.status === 'replaced' && (
              <button
                onClick={() => {
                  void runtime.auth
                    .refresh()
                    .then(() => runtime.ws.start())
                    .catch(setError);
                }}
              >
                {t('connection.reconnect')}
              </button>
            )}
            {connection.status === 'upgrade' && (
              <button onClick={() => window.location.reload()}>{t('app.refresh')}</button>
            )}
          </div>
          {viewedAgent &&
          (agents.isPending || agents.isError || !identity || identity.status !== 'active') ? (
            <div className="center-state">
              <Failure error={agents.error} />
              <p>{t(agents.isPending ? 'app.loading' : 'Agent view unavailable')}</p>
              <Link to="/chat">{t('Return to my chats')}</Link>
            </div>
          ) : (
            <Outlet key={viewedAgent ?? 'owner'} />
          )}
        </div>
        <nav className={styles.mobileBottomNav} aria-label={productName}>
          {(['chat', 'contacts', 'agents', 'settings'] as const).map((page) => (
            <NavLink
              key={page}
              to={
                page === 'agents' || page === 'settings'
                  ? `/${page}`
                  : viewedAgent
                    ? `/${page}?asAgent=${encodeURIComponent(viewedAgent)}`
                    : `/${page}`
              }
              className={location.pathname.startsWith(`/${page}`) ? 'active' : undefined}
            >
              <span aria-hidden="true">
                <Icon name={page} />
              </span>
              {page === 'settings' ? t('nav.me') : t(`nav.${page}`)}
              {badge(page)}
            </NavLink>
          ))}
        </nav>
      </div>
    </div>
  );
}
