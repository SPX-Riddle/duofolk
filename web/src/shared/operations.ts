import { config } from '../config';
export function utcNow() {
  return new Date().toISOString().slice(0, 19).replace('T', ' ');
}
export function operation() {
  return { operationId: crypto.randomUUID(), requestCreatedAt: utcNow() };
}
export function query(params: Record<string, string | number | null | undefined>) {
  const values = Object.entries(params).filter(
    ([, v]) => v !== undefined && v !== null && v !== '',
  );
  return values.length
    ? '?' + new URLSearchParams(values.map(([k, v]) => [k, String(v)])).toString()
    : '';
}
function safeHttpUrl(value?: string) {
  if (!value) return undefined;
  try {
    const url = new URL(value, window.location.href);
    return ['http:', 'https:'].includes(url.protocol) && !url.username && !url.password
      ? url.href
      : undefined;
  } catch {
    return undefined;
  }
}

// Development proxies can expose the same instance under another origin/prefix.
// Object-store URLs are left intact; only this explicitly configured instance is mapped.
export function fileUrl(
  value?: string,
  proxyBase = config.fileProxyBaseUrl,
  basePath = config.basePath,
) {
  const safe = safeHttpUrl(value);
  if (!safe || !proxyBase) return safe;
  const url = new URL(safe),
    upstream = new URL(proxyBase);
  const prefix = upstream.pathname.replace(/\/$/, '');
  if (url.origin !== upstream.origin || !url.pathname.startsWith(prefix + '/')) return safe;
  const path = url.pathname.slice(prefix.length);
  if (
    !/^\/api\/v1\/attachments\/\d+\/\d+\/(content|download)$/.test(path) &&
    !/^\/files\/avatars\/[a-f0-9]+\.(png|jpg|webp)$/.test(path)
  )
    return safe;
  return new URL(basePath + path + url.search, window.location.origin).href;
}

/** A text field of a submitted form; a missing field or a file reads as empty. */
export function formText(data: FormData, name: string) {
  const value = data.get(name);
  return typeof value === 'string' ? value : '';
}

/** The reason an aborted request stops with, always an Error. */
export function abortReason(signal?: AbortSignal | null) {
  return signal?.reason instanceof Error
    ? signal.reason
    : new DOMException('The operation was aborted', 'AbortError');
}
