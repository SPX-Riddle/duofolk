import { lazy, Suspense } from 'react';
import { Route, Routes, Navigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { AuthPage } from './features/auth/AuthPage';
import { RequireSession } from './features/auth/RequireSession';
import { Workspace } from './app/Workspace';
const ChatPage = lazy(() => import('./features/chat/ChatPage'));
const AgentReadOnly = lazy(() =>
  import('./features/chat/AgentReadOnly').then((m) => ({ default: m.AgentReadOnly })),
);
const ContactsPage = lazy(() => import('./features/contacts/ContactsPage'));
const SettingsPage = lazy(() => import('./features/settings/SettingsPage'));
const AgentsPage = lazy(() => import('./features/agents/AgentsPage'));
const AdminApp = lazy(() => import('./features/admin/AdminApp'));
export function App() {
  const { t } = useTranslation();
  return (
    <Suspense fallback={<p role="status">{t('app.loading')}</p>}>
      <Routes>
        <Route path="/admin/*" element={<AdminApp />} />
        <Route path="/login" element={<AuthPage key="login" mode="login" />} />
        <Route path="/register" element={<AuthPage key="register" mode="register" />} />
        <Route path="/reset-password" element={<AuthPage key="reset" mode="reset" />} />
        <Route element={<RequireSession />}>
          <Route element={<Workspace />}>
            <Route path="/chat" element={<ChatPage />} />
            <Route path="/chat/:conversationId" element={<ChatPage />} />
            <Route path="/contacts" element={<ContactsPage />} />
            <Route path="/settings" element={<SettingsPage />} />
            <Route path="/agents" element={<AgentsPage key="list" />} />
            <Route path="/agents/:agentId" element={<Navigate to="/agents" replace />} />
            <Route path="/agents/:agentId/chat/:conversationId" element={<AgentReadOnly />} />
          </Route>
        </Route>
        <Route path="*" element={<Navigate to="/chat" replace />} />
      </Routes>
    </Suspense>
  );
}
