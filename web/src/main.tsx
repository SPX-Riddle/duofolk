// First, so the layer order is declared before any component stylesheet; otherwise the reset wins.
import './styles/layers.css';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { Root } from './Root';
import { preferredLanguage, setLanguage } from './shared/i18n';
import { randomUUID } from './shared/uuid';
import './styles/index.css';
// Browsers expose crypto.randomUUID only in secure contexts; intranet instances may be served over HTTP.
if (typeof crypto.randomUUID !== 'function') crypto.randomUUID = randomUUID;
const root = createRoot(document.getElementById('root')!);
void setLanguage(preferredLanguage())
  .then(() =>
    root.render(
      <StrictMode>
        <Root />
      </StrictMode>,
    ),
  )
  .catch(() =>
    root.render(
      <main className="center-state">
        <p role="alert">
          This page could not be loaded. Please refresh to get the current version.
        </p>
        <button onClick={() => window.location.reload()}>Refresh page</button>
      </main>,
    ),
  );
