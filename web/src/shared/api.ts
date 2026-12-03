import { abortReason } from './operations';
import { config } from '../config';
import { errors } from './protocol/constants';
import { SessionScope, StaleResponseError } from './session';

export class ApiError extends Error {
  constructor(
    public readonly status: number,
    public readonly code: number,
    public readonly data: unknown = null,
  ) {
    super(`Request failed (${code})`);
    this.name = 'ApiError';
  }
}

/** The target is gone, or the caller may no longer see it. */
export function isInaccessible(error: unknown) {
  return (
    error instanceof ApiError &&
    [errors.NOT_FOUND, errors.FORBIDDEN, errors.NOT_MEMBER].some((code) => code === error.code)
  );
}
type Options<T> = Omit<RequestInit, 'body'> & {
  body?: unknown;
  binary?: Blob;
  public?: boolean;
  active?: boolean;
  validate?: (value: unknown) => value is T;
};
export class ApiClient {
  constructor(
    readonly scope: SessionScope,
    private readonly baseUrl = config.apiBaseUrl,
    private readonly fetcher: typeof fetch = (...args) => fetch(...args),
  ) {}
  async request<T>(path: string, options: Options<T> = {}): Promise<T> {
    if (!path.startsWith('/api/') || path.includes('\\') || path.includes('://'))
      throw new Error('Invalid API path');
    const generation = this.scope.generation;
    const { body, binary, public: isPublic = false, active = false, validate, ...init } = options;
    const method = (init.method ?? 'GET').toUpperCase();
    const headers = new Headers(init.headers);
    if (body !== undefined) headers.set('Content-Type', 'application/json');
    if (active && method === 'GET') headers.set('X-Duofolk-Activity', 'active');
    const current = () => {
      // A public request carries no credential and predates any login, so its result
      // stays valid across session generations; the boot may otherwise swallow it.
      if (!isPublic && !this.scope.current(generation)) throw new StaleResponseError();
    };
    for (let attempt = 0; ; attempt++) {
      current();
      let response: Response;
      try {
        response = await this.fetcher(`${this.baseUrl}${path}`, {
          ...init,
          method,
          credentials: 'same-origin',
          headers,
          body: binary ?? (body === undefined ? undefined : JSON.stringify(body)),
          signal: init.signal
            ? AbortSignal.any([init.signal, AbortSignal.timeout(15000)])
            : AbortSignal.timeout(15000),
        });
      } catch (cause) {
        current();
        if (init.signal?.aborted) throw cause;
        if (method === 'GET' && attempt === 0) {
          await this.backoff(init.signal);
          continue;
        }
        throw new ApiError(0, errors.UNAVAILABLE);
      }
      current();
      const raw: unknown = await response.json().catch(() => null);
      current();
      const envelope =
        raw &&
        typeof raw === 'object' &&
        'code' in raw &&
        typeof raw.code === 'number' &&
        'data' in raw
          ? { code: raw.code, data: raw.data }
          : null;
      const code =
        envelope?.code ?? (response.status === 401 ? errors.AUTH_REQUIRED : errors.UNAVAILABLE);
      if (
        !isPublic &&
        (response.status === 401 ||
          [
            errors.AUTH_REQUIRED,
            errors.CREDENTIAL_INVALID,
            errors.ACCOUNT_BANNED,
            errors.USER_DEACTIVATED,
          ].some((n) => n === code))
      ) {
        const expectedAnonymous =
          !this.scope.store.getState().user &&
          (code === errors.AUTH_REQUIRED || code === errors.CREDENTIAL_INVALID);
        this.scope.invalidate(generation, expectedAnonymous ? null : code, envelope?.data);
        throw new ApiError(response.status, code, envelope?.data);
      }
      if (method === 'GET' && attempt === 0 && [502, 503, 504].includes(response.status)) {
        await this.backoff(init.signal);
        continue;
      }
      if (response.status !== 200 || code !== 200 || !envelope)
        throw new ApiError(response.status, code, envelope?.data);
      if (validate && !validate(envelope.data)) throw new ApiError(502, errors.INVALID_MESSAGE);
      return envelope.data as T;
    }
  }
  private async backoff(signal?: AbortSignal | null) {
    await new Promise<void>((resolve, reject) => {
      if (signal?.aborted) {
        reject(abortReason(signal));
        return;
      }
      const abort = () => {
        clearTimeout(timer);
        reject(abortReason(signal));
      };
      const timer = setTimeout(() => {
        signal?.removeEventListener('abort', abort);
        resolve();
      }, 250);
      signal?.addEventListener('abort', abort, { once: true });
    });
  }
}
