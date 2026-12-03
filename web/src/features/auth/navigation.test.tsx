import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { I18nextProvider } from 'react-i18next';
import { createRuntime } from '../../app/runtime';
import { RuntimeContext } from '../../app/context';
import { i18n, setLanguage } from '../../shared/i18n';
import { alice } from '../../test/fixtures';
import { AuthPage } from './AuthPage';
import { RequireSession } from './RequireSession';

beforeEach(() => setLanguage('en'));

function Location() {
  const location = useLocation();
  return <output data-testid="location">{location.pathname + location.search}</output>;
}

function show(path: string, basename: string) {
  const runtime = createRuntime();
  runtime.scope.invalidate(0);
  render(
    <RuntimeContext.Provider value={runtime}>
      <I18nextProvider i18n={i18n}>
        <MemoryRouter basename={basename || '/'} initialEntries={[basename + path]}>
          <Location />
          <Routes>
            <Route path="/login" element={<AuthPage mode="login" />} />
            <Route element={<RequireSession />}>
              <Route path="/chat" element={<p>Chat destination</p>} />
              <Route path="/contacts" element={<p>Contacts destination</p>} />
              <Route path="/agents" element={<p>Agents destination</p>} />
              <Route path="/settings" element={<p>Settings destination</p>} />
            </Route>
          </Routes>
        </MemoryRouter>
      </I18nextProvider>
    </RuntimeContext.Provider>,
  );
  return runtime;
}

describe.each(['', '/chat', '/nested/site'])('login navigation under "%s"', (basename) => {
  it.each(['/chat', '/contacts?tab=requests', '/agents', '/settings'])(
    'redirects %s to login without a return parameter',
    async (path) => {
      show(path, basename);
      await screen.findByRole('button', { name: 'Sign in' });
      expect(screen.getByTestId('location').textContent).toBe('/login');
    },
  );

  it.each(['', '?next=%2Fcontacts', '?next=%2Fagents', '?next=https://example.org'])(
    'opens chat after login with query "%s"',
    async (query) => {
      const runtime = show(`/login${query}`, basename);
      vi.spyOn(runtime.auth, 'login').mockImplementation(async () => {
        runtime.scope.accept(runtime.scope.generation, alice);
      });
      const user = userEvent.setup();
      await user.type(screen.getByLabelText('Email'), 'alice@example.org');
      await user.type(screen.getByLabelText('Password'), 'password123');
      await user.click(screen.getByRole('button', { name: 'Sign in' }));
      await screen.findByText('Chat destination');
      expect(screen.getByTestId('location').textContent).toBe('/chat');
    },
  );
});
