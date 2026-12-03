import type { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClientProvider } from '@tanstack/react-query';
import { I18nextProvider } from 'react-i18next';
import { createRuntime } from '../app/runtime';
import { RuntimeContext } from '../app/context';
import { i18n } from '../shared/i18n';
import { alice } from './fixtures';
export function testProviders(path = '/chat') {
  const runtime = createRuntime();
  runtime.scope.accept(0, alice);
  function Wrapper({ children }: { children: ReactNode }) {
    return (
      <RuntimeContext.Provider value={runtime}>
        <QueryClientProvider client={runtime.queries}>
          <I18nextProvider i18n={i18n}>
            <MemoryRouter initialEntries={[path]}>{children}</MemoryRouter>
          </I18nextProvider>
        </QueryClientProvider>
      </RuntimeContext.Provider>
    );
  }
  return { runtime, Wrapper };
}
