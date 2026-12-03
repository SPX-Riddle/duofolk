import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { ApiClient, ApiError } from './api';
import { SessionScope, StaleResponseError } from './session';
import { alice, bob, deferred, envelope } from '../test/fixtures';
import { validateAuthMeData } from './protocol/validators';
const server = setupServer();
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }));
afterEach(() => server.resetHandlers());
afterAll(() => server.close());
function client() {
  const scope = new SessionScope();
  scope.accept(0, alice);
  return { scope, api: new ApiClient(scope, 'http://localhost') };
}
describe('HTTP authentication and error boundaries', () => {
  it('treats an initial anonymous session as normal, without an expired-session alert', async () => {
    server.use(
      http.get('http://localhost/api/v1/me', () =>
        HttpResponse.json(envelope(null, 10001), { status: 401 }),
      ),
    );
    const scope = new SessionScope();
    const api = new ApiClient(scope, 'http://localhost');
    await expect(api.request('/api/v1/me')).rejects.toMatchObject({ code: 10001 });
    expect(scope.store.getState()).toMatchObject({ status: 'anonymous', reason: null });
  });
  it('retains the ban reason for the signed-out page', async () => {
    server.use(
      http.get('http://localhost/api/v1/me', () =>
        HttpResponse.json(envelope({ reason: 'Policy violation' }, 20001)),
      ),
    );
    const { api, scope } = client();
    await expect(api.request('/api/v1/me')).rejects.toMatchObject({ code: 20001 });
    expect(scope.store.getState()).toMatchObject({
      status: 'anonymous',
      reason: 20001,
      banReason: 'Policy violation',
    });
  });
  it('requires HTTP 200 and business code 200', async () => {
    server.use(http.get('http://localhost/api/v1/me', () => HttpResponse.json(envelope(alice))));
    const { api } = client();
    expect(await api.request('/api/v1/me', { validate: validateAuthMeData })).toEqual(alice);
    server.use(
      http.get('http://localhost/api/v1/me', () => HttpResponse.json(envelope(null, 20013))),
    );
    await expect(api.request('/api/v1/me')).rejects.toMatchObject({ code: 20013 });
  });
  it('retains business error data and does not retry rejection', async () => {
    const handler = vi.fn(() => HttpResponse.json(envelope({ retryAfterSeconds: 12 }, 10006)));
    server.use(http.get('http://localhost/api/v1/me', handler));
    const { api } = client();
    await expect(api.request('/api/v1/me')).rejects.toMatchObject({
      code: 10006,
      data: { retryAfterSeconds: 12 },
    });
    expect(handler).toHaveBeenCalledTimes(1);
  });
  it('clears only the current scope on 401', async () => {
    server.use(
      http.get('http://localhost/api/v1/me', () =>
        HttpResponse.json(envelope(null, 10001), { status: 401 }),
      ),
    );
    const { scope, api } = client();
    const clear = vi.fn();
    scope.onClear(clear);
    await expect(api.request('/api/v1/me')).rejects.toBeInstanceOf(ApiError);
    expect(scope.store.getState().status).toBe('anonymous');
    expect(clear).toHaveBeenCalledOnce();
  });
  it('discards an old 401 after account switching', async () => {
    const answer = deferred<Response>();
    const requested = deferred<void>();
    server.use(
      http.get('http://localhost/api/v1/me', () => {
        requested.resolve();
        return answer.promise;
      }),
    );
    const { scope, api } = client();
    const result = api.request('/api/v1/me');
    const assertion = expect(result).rejects.toBeInstanceOf(StaleResponseError);
    await requested.promise;
    scope.accept(scope.begin(), bob);
    answer.resolve(HttpResponse.json(envelope(null, 10001), { status: 401 }));
    await assertion;
    expect(scope.store.getState().user).toEqual(bob);
  });
  it('discards an old successful response too', async () => {
    const answer = deferred<Response>();
    const requested = deferred<void>();
    server.use(
      http.get('http://localhost/api/v1/me', () => {
        requested.resolve();
        return answer.promise;
      }),
    );
    const { scope, api } = client();
    const result = api.request('/api/v1/me');
    const assertion = expect(result).rejects.toBeInstanceOf(StaleResponseError);
    await requested.promise;
    scope.accept(scope.begin(), bob);
    answer.resolve(HttpResponse.json(envelope(alice)));
    await assertion;
  });
  it('applies a public request even when the login generation moved while it was in flight', async () => {
    const answer = deferred<Response>();
    const requested = deferred<void>();
    server.use(
      http.post('http://localhost/api/v1/auth/challenges', () => {
        requested.resolve();
        return answer.promise;
      }),
    );
    const { scope, api } = client();
    const challenge = { challengeId: 'c1', image: 'aGk=', expiresInSeconds: 120 };
    const result = api.request('/api/v1/auth/challenges', {
      method: 'POST',
      body: { action: 'emailCode' },
      public: true,
    });
    await requested.promise;
    // The boot of the page finished (401 on /me) after the visitor had already clicked.
    scope.invalidate(scope.generation);
    answer.resolve(HttpResponse.json(envelope(challenge)));
    expect(await result).toEqual(challenge);
  });
  it('keeps credentials and retries a 503 read only once', async () => {
    const handler = vi.fn(() => HttpResponse.json(envelope(null, 10002), { status: 503 }));
    server.use(http.get('http://localhost/api/v1/me', handler));
    const { scope, api } = client();
    await expect(api.request('/api/v1/me')).rejects.toMatchObject({ code: 10002 });
    expect(handler).toHaveBeenCalledTimes(2);
    expect(scope.store.getState().user).toEqual(alice);
  });
  it('never retries a write after an ambiguous service failure', async () => {
    const handler = vi.fn(() => new HttpResponse('<html>Bad gateway</html>', { status: 502 }));
    server.use(http.post('http://localhost/api/v1/test', handler));
    const { api, scope } = client();
    await expect(api.request('/api/v1/test', { method: 'POST', body: {} })).rejects.toMatchObject({
      status: 502,
    });
    expect(handler).toHaveBeenCalledOnce();
    expect(scope.store.getState().user).toEqual(alice);
  });
  it.each([404, 405, 413])('does not retry HTTP %s', async (status) => {
    const handler = vi.fn(() => new HttpResponse(null, { status }));
    server.use(http.get('http://localhost/api/v1/test', handler));
    await expect(client().api.request('/api/v1/test')).rejects.toMatchObject({ status });
    expect(handler).toHaveBeenCalledOnce();
  });
  it('retries a network error for reads and preserves the caller headers', async () => {
    let attempts = 0;
    server.use(
      http.get('http://localhost/api/v1/me', ({ request }) => {
        expect(request.headers.get('X-Test')).toBe('kept');
        expect(request.headers.get('X-Duofolk-Activity')).toBeNull();
        return ++attempts === 1 ? HttpResponse.error() : HttpResponse.json(envelope(alice));
      }),
    );
    expect(
      await client().api.request('/api/v1/me', { headers: new Headers({ 'X-Test': 'kept' }) }),
    ).toEqual(alice);
    expect(attempts).toBe(2);
  });
  it('adds activity only on explicitly active reads', async () => {
    server.use(
      http.get('http://localhost/api/v1/me', ({ request }) => {
        expect(request.headers.get('X-Duofolk-Activity')).toBe('active');
        return HttpResponse.json(envelope(alice));
      }),
    );
    await client().api.request('/api/v1/me', { active: true });
  });
  it('validates success data before making it available to pages', async () => {
    server.use(
      http.get('http://localhost/api/v1/me', () => HttpResponse.json(envelope({ id: 42 }))),
    );
    await expect(
      client().api.request('/api/v1/me', { validate: validateAuthMeData }),
    ).rejects.toMatchObject({ code: 10011 });
  });
  it('public login rejection does not clear another session realm', async () => {
    server.use(
      http.post('http://localhost/api/v1/auth/login', () =>
        HttpResponse.json(envelope(null, 10003), { status: 401 }),
      ),
    );
    const { scope, api } = client();
    await expect(
      api.request('/api/v1/auth/login', { method: 'POST', public: true, body: {} }),
    ).rejects.toMatchObject({ code: 10003 });
    expect(scope.store.getState().user).toEqual(alice);
  });
});
