import { adminEndpoints } from './api';
import { intervals } from '../../shared/intervals';
import { createStore } from 'zustand/vanilla';
import { ApiClient, ApiError } from '../../shared/api';
import { SessionScope } from '../../shared/session';
import type { AdminMeData, AdminLoginData } from '../../shared/protocol/http';
import { config } from '../../config';
import type { AdminCommand } from './OperationPanel';
export function createAdminRuntime() {
  const scope = new SessionScope(),
    api = new ApiClient(scope);
  const store = createStore(() => ({
    admin: null as AdminMeData | null,
    checking: true,
    error: undefined as unknown,
  }));
  const commands = new Map<string, AdminCommand>();
  let channel: BroadcastChannel | undefined;
  let active = false;
  scope.onClear(() => {
    commands.clear();
    store.setState({ admin: null });
  });
  const refresh = async () => {
    const generation = scope.generation;
    try {
      const admin = await api.request<AdminMeData>(adminEndpoints.me);
      if (scope.current(generation)) {
        const previous = store.getState().admin;
        if (previous && (previous.id !== admin.id || previous.role !== admin.role)) scope.begin();
        store.setState({ admin, checking: false, error: undefined });
      }
    } catch (error) {
      if (!scope.current(generation) && !(error instanceof ApiError && error.status === 401))
        return;
      store.setState({
        checking: false,
        error: error instanceof ApiError && error.status === 401 ? undefined : error,
      });
    }
  };
  const changed = () => {
    scope.begin();
    void refresh();
  };
  const foreground = () => {
    if (document.visibilityState === 'visible') void refresh();
  };
  let timer: ReturnType<typeof setInterval>;
  return {
    scope,
    commands,
    api,
    store,
    refresh,
    async login(username: string, password: string) {
      const generation = scope.begin();
      const result = await api.request<AdminLoginData>(adminEndpoints.login, {
        method: 'POST',
        body: { username, password },
        public: true,
      });
      if (scope.current(generation)) {
        store.setState({ admin: result.admin, checking: false, error: undefined });
        channel?.postMessage('changed');
      }
    },
    async logout() {
      await api.request(adminEndpoints.logout, { method: 'POST', body: {} });
      scope.invalidate(scope.generation);
      channel?.postMessage('changed');
    },
    async password(oldPassword: string, newPassword: string) {
      await api.request(adminEndpoints.myPassword, {
        method: 'PUT',
        body: { oldPassword, newPassword },
      });
      await refresh();
      channel?.postMessage('changed');
    },
    start() {
      if (active) return;
      active = true;
      if (typeof BroadcastChannel !== 'undefined') {
        channel = new BroadcastChannel('duofolk-admin-session:' + config.basePath);
        channel.onmessage = changed;
      }
      window.addEventListener('focus', foreground);
      document.addEventListener('visibilitychange', foreground);
      timer = setInterval(foreground, intervals.poll);
      void refresh();
    },
    stop() {
      active = false;
      clearInterval(timer);
      channel?.close();
      window.removeEventListener('focus', foreground);
      document.removeEventListener('visibilitychange', foreground);
      scope.begin();
    },
  };
}
export type AdminRuntime = ReturnType<typeof createAdminRuntime>;
export function csvCell(value: string | number | boolean | null | undefined) {
  const text = String(value ?? '');
  return '"' + (/^[=+\-@\t\r]/.test(text) ? "'" : '') + text.replaceAll('"', '""') + '"';
}
