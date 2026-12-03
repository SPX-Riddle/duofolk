import { endpoints } from '../shared/endpoints';
import { createStore } from 'zustand/vanilla';
import { config, parseConfigScript } from '../config';
import type { AgentsOnboardingCodesData } from '../shared/protocol/http';
import { AuthController } from '../features/auth/controller';
import { ApiClient } from '../shared/api';
import { createQueryClient } from '../shared/query';
import { invalidatePaths } from '../shared/resource';
import { SessionScope } from '../shared/session';
import { WebSocketClient, type ConnectionSnapshot } from '../shared/ws';
import { ChatController } from '../features/chat/controller';
import { reloadForUpgrade } from './upgrade';
import { setLanguage, storedLanguage } from '../shared/i18n';
import { applyPresence } from '../shared/presence';

export function createRuntime() {
  const scope = new SessionScope();
  const api = new ApiClient(scope);
  const queries = createQueryClient();
  const chat = new ChatController(
    api,
    scope,
    queries,
    () => void invalidatePaths(queries, scope.generation, endpoints.agents.list),
  );
  const onboardingRequests = new Map<string, Promise<AgentsOnboardingCodesData>>();
  const ui = createStore(() => ({
    connection: { status: 'stopped', showReconnecting: false } as ConnectionSnapshot,
    displayTimeZone: config.displayTimeZone,
    limits: config.limits,
    updateAvailable: false,
  }));
  let channel: BroadcastChannel | undefined;
  const auth = new AuthController(scope, api, () =>
    channel?.postMessage({ type: 'sessionChanged' }),
  );
  let active = false;
  const checkVersion = async () => {
    const generation = scope.generation;
    try {
      const response = await fetch(`${config.basePath}/config.js`, {
        cache: 'no-store',
        signal: AbortSignal.timeout(5000),
      });
      if (!response.ok) return;
      const next = parseConfigScript(await response.text());
      // Any new release reloads the page at once; the banner remains only when a reload just happened.
      if (
        active &&
        scope.current(generation) &&
        next.version !== config.version &&
        !reloadForUpgrade()
      )
        ui.setState({ updateAvailable: true });
    } catch {
      /* A version check must not interrupt a healthy connection. */
    }
  };
  const ws = new WebSocketClient(api, scope, {
    state: (connection) => {
      ui.setState({ connection });
      if (connection.status !== 'ready') chat.disconnected();
    },
    welcome: (data) =>
      ui.setState({ limits: data.limits, displayTimeZone: data.time.displayTimeZone }),
    load: () => chat.synchronize(),
    reset: () => chat.reset(),
    event: (event, replay) => chat.event(event, replay),
    frame: (frame) => {
      chat.frame(frame, ui.getState().limits.maxTextCodePoints);
      if (frame.type === 'presence') {
        // A presence change updates the answers already shown; it never triggers another query.
        const { userId, state } = frame.data;
        applyPresence(queries, userId, state === 'online');
      }
    },
    reconnected: () => {
      chat.connected();
      void checkVersion();
    },
    pong: () => chat.serviceAvailable(),
  });
  chat.attach(ws);
  scope.onClear(() => {
    onboardingRequests.clear();
    chat.clear();
    ws.stop();
    queries.clear();
  });
  let disconnectStore: (() => void) | undefined;
  const check = async () => {
    // Signed-out pages learn about sign-in from the session broadcast, and a pending check needs no duplicate.
    if (!active || document.visibilityState !== 'visible') return;
    const { status } = scope.store.getState();
    if (status === 'anonymous' || status === 'checking') return;
    void invalidatePaths(queries, scope.generation, endpoints.agents.list);
    try {
      await auth.refresh();
      ws.wake();
    } catch {
      /* Keep credentials and let the connection retry. */
    }
  };
  const reconcile = () => {
    void check();
  };
  const reloadFailure = (event: Event) => {
    event.preventDefault();
    if (!reloadForUpgrade()) ui.setState({ updateAvailable: true });
  };
  const offline = () => ws.offline();
  /** Marks the current session's queries under the given endpoint prefixes as stale. */
  const invalidate = (...prefixes: string[]) =>
    invalidatePaths(queries, scope.generation, ...prefixes);
  return {
    scope,
    issueOnboarding(agentId?: string) {
      const key = agentId ?? 'new';
      const existing = onboardingRequests.get(key);
      if (existing) return existing;
      const request = api.request<AgentsOnboardingCodesData>(
        agentId ? endpoints.agents.reconnect(agentId) : endpoints.agents.onboardingCodes,
        { method: 'POST', body: {} },
      );
      onboardingRequests.set(key, request);
      const clear = () => {
        if (onboardingRequests.get(key) === request) onboardingRequests.delete(key);
      };
      void request.then(clear, clear);
      return request;
    },
    chat,
    api,
    queries,
    invalidate,
    ui,
    auth,
    ws,
    start() {
      if (active) return;
      active = true;
      if (typeof BroadcastChannel !== 'undefined') {
        channel = new BroadcastChannel('duofolk-session:' + config.basePath);
        channel.onmessage = (event: MessageEvent<{ type?: string }>) => {
          if (event.data?.type === 'sessionChanged') void auth.changedElsewhere().catch(() => {});
        };
      }
      disconnectStore = scope.store.subscribe((next, previous) => {
        if (
          next.status === 'authenticated' &&
          (previous.status !== 'authenticated' || next.generation !== previous.generation)
        )
          ws.start();
        if (next.user && next.user.language !== previous.user?.language)
          void setLanguage(storedLanguage() ?? next.user.language);
      });
      window.addEventListener('online', reconcile);
      window.addEventListener('offline', offline);
      window.addEventListener('focus', reconcile);
      window.addEventListener('pageshow', reconcile);
      document.addEventListener('visibilitychange', reconcile);
      window.addEventListener('vite:preloadError', reloadFailure);
      void auth.refresh(true).catch(() => {});
    },
    stop() {
      active = false;
      disconnectStore?.();
      channel?.close();
      channel = undefined;
      window.removeEventListener('online', reconcile);
      window.removeEventListener('offline', offline);
      window.removeEventListener('focus', reconcile);
      window.removeEventListener('pageshow', reconcile);
      document.removeEventListener('visibilitychange', reconcile);
      window.removeEventListener('vite:preloadError', reloadFailure);
      scope.begin();
    },
  };
}
export type Runtime = ReturnType<typeof createRuntime>;
