import { useEffect, useState } from 'react';
import { BrowserRouter } from 'react-router-dom';
import { QueryClientProvider } from '@tanstack/react-query';
import { I18nextProvider } from 'react-i18next';
import { App } from './App';
import { config } from './config';
import { createRuntime } from './app/runtime';
import { RuntimeContext } from './app/context';
import { i18n } from './shared/i18n';
export function Root() {
  const [runtime] = useState(createRuntime);
  useEffect(() => {
    runtime.start();
    return () => runtime.stop();
  }, [runtime]);
  return (
    <RuntimeContext.Provider value={runtime}>
      <QueryClientProvider client={runtime.queries}>
        <I18nextProvider i18n={i18n}>
          <BrowserRouter basename={config.basePath || undefined}>
            <App />
          </BrowserRouter>
        </I18nextProvider>
      </QueryClientProvider>
    </RuntimeContext.Provider>
  );
}
