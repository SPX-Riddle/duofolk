import { limits, product } from './shared/protocol/constants';
import type { WebWelcome } from './shared/protocol/web';

type EffectiveLimits = WebWelcome['data']['limits'];
type RuntimeConfig = {
  basePath: string;
  apiBaseUrl: string;
  wsBaseUrl: string;
  displayTimeZone: string;
  registrationMode: 'open' | 'invite' | 'closed';
  version: string;
  fileProxyBaseUrl?: string;
  limits: EffectiveLimits;
};
declare global {
  interface Window {
    __DUOFOLK_CONFIG__?: Partial<RuntimeConfig>;
  }
}
export function normalizeBasePath(value: string): string {
  if (!value || value === '/') return '';
  if (!/^(?:\/[a-zA-Z0-9_-]+)+\/?$/.test(value)) throw new Error('Invalid deployment base path');
  return value.replace(/\/$/, '');
}
export function validTimeZone(zone: string): boolean {
  try {
    new Intl.DateTimeFormat('en', { timeZone: zone });
    return true;
  } catch {
    return false;
  }
}
export function validateLimits(value: EffectiveLimits): EffectiveLimits {
  const ranges: Record<keyof EffectiveLimits, [number, number]> = {
    maxFrameBytes: [1, limits.frame.maxBytes],
    pingIntervalSeconds: [1, 60],
    idleTimeoutSeconds: [2, 300],
    maxTextCodePoints: [1, limits.message.maxTextCodePoints],
    maxAttachments: [1, limits.message.maxAttachments],
    maxFullTextAttachments: [0, limits.message.maxFullTextAttachments],
    maxFileBytes: [1, limits.message.maxFileBytes],
    webSyncIntervalSeconds: [
      limits.web.syncIntervalSeconds.min,
      limits.web.syncIntervalSeconds.max,
    ],
  };
  for (const [key, [min, max]] of Object.entries(ranges)) {
    const n = value[key as keyof EffectiveLimits];
    if (!Number.isInteger(n) || n < min || n > max)
      throw new Error(`Invalid runtime limit: ${key}`);
  }
  if (value.idleTimeoutSeconds <= value.pingIntervalSeconds)
    throw new Error('Invalid heartbeat limits');
  return { ...value };
}
export function readConfig(raw: Partial<RuntimeConfig> = {}): RuntimeConfig {
  const basePath = normalizeBasePath(raw.basePath ?? '');
  const displayTimeZone = raw.displayTimeZone ?? 'Asia/Shanghai';
  if (!validTimeZone(displayTimeZone)) throw new Error('Invalid display time zone');
  const registrationMode = raw.registrationMode ?? 'closed';
  if (!['open', 'invite', 'closed'].includes(registrationMode))
    throw new Error('Invalid registration mode');
  if (raw.fileProxyBaseUrl) {
    const url = new URL(raw.fileProxyBaseUrl);
    if (
      !['http:', 'https:'].includes(url.protocol) ||
      url.username ||
      url.password ||
      url.search ||
      url.hash
    )
      throw new Error('Invalid file proxy base');
  }
  const apiBaseUrl = raw.apiBaseUrl ?? basePath;
  const wsBaseUrl = raw.wsBaseUrl ?? '';
  // Credentials must stay on this instance; deployment prefixes are not external API URLs.
  if (normalizeBasePath(apiBaseUrl) !== basePath)
    throw new Error('API base must match deployment base');
  if (wsBaseUrl) {
    const url = new URL(wsBaseUrl);
    if (
      !['ws:', 'wss:'].includes(url.protocol) ||
      url.host !== window.location.host ||
      url.username ||
      url.password ||
      url.search ||
      url.hash ||
      url.pathname.replace(/\/$/, '') !== basePath
    )
      throw new Error('WebSocket base must match this instance');
  }
  return {
    basePath,
    fileProxyBaseUrl: raw.fileProxyBaseUrl,
    apiBaseUrl,
    wsBaseUrl,
    displayTimeZone,
    registrationMode,
    version: raw.version ?? 'development',
    limits: validateLimits(
      raw.limits ?? {
        maxFrameBytes: limits.frame.maxBytes,
        pingIntervalSeconds: 30,
        idleTimeoutSeconds: 75,
        maxTextCodePoints: limits.message.maxTextCodePoints,
        maxAttachments: limits.message.maxAttachments,
        maxFullTextAttachments: limits.message.maxFullTextAttachments,
        maxFileBytes: limits.message.maxFileBytes,
        webSyncIntervalSeconds: limits.web.syncIntervalSeconds.default,
      },
    ),
  };
}
export const config = readConfig(window.__DUOFOLK_CONFIG__);
export const productName = product.product;
// Deployment-generated config is JSON in an assignment; never execute fetched JavaScript.
export function parseConfigScript(script: string): RuntimeConfig {
  const match = script.trim().match(/^window\.__DUOFOLK_CONFIG__\s*=\s*(\{[\s\S]*\})\s*;?$/);
  if (!match) throw new Error('Invalid runtime config');
  return readConfig(JSON.parse(match[1]) as Partial<RuntimeConfig>);
}
