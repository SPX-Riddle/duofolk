import { describe, expect, it, vi } from 'vitest';
import { AuthController } from './controller';
import { ApiClient, ApiError } from '../../shared/api';
import { SessionScope } from '../../shared/session';
import { alice, bob, deferred } from '../../test/fixtures';
import { createQueryClient } from '../../shared/query';
function setup() {
  const scope = new SessionScope(),
    api = new ApiClient(scope),
    broadcast = vi.fn();
  const auth = new AuthController(scope, api, broadcast);
  return { scope, api, broadcast, auth };
}
describe('login generation and reconciliation', () => {
  it('clears protected caches when identity changes without a broadcast', async () => {
    const { scope, api, auth } = setup();
    scope.accept(0, alice);
    const query = createQueryClient();
    query.setQueryData(['messages'], ['private']);
    scope.onClear(() => query.clear());
    vi.spyOn(api, 'request').mockResolvedValue(bob);
    await auth.refresh();
    expect(scope.store.getState().user).toEqual(bob);
    expect(scope.generation).toBe(1);
    expect(query.getQueryData(['messages'])).toBeUndefined();
  });
  it('does not clear caches for the same user on passive refresh', async () => {
    const { scope, api, auth } = setup();
    scope.accept(0, alice);
    const clear = vi.fn();
    scope.onClear(clear);
    vi.spyOn(api, 'request').mockResolvedValue(alice);
    await auth.refresh();
    expect(clear).not.toHaveBeenCalled();
  });
  it('prevents an earlier reconciliation from replacing the latest one', async () => {
    const { scope, api, auth } = setup();
    const earlier = deferred<unknown>();
    vi.spyOn(api, 'request').mockReturnValueOnce(earlier.promise).mockResolvedValueOnce(bob);
    const first = auth.refresh();
    await auth.refresh();
    earlier.resolve(alice);
    await first;
    expect(scope.store.getState().user).toEqual(bob);
  });
  it('blocks passive refresh while login can change the cookie', async () => {
    const { scope, api, auth, broadcast } = setup();
    const answer = deferred<unknown>();
    const request = vi.spyOn(api, 'request').mockReturnValue(answer.promise);
    const login = auth.login({ email: 'b@example.org', password: 'password' });
    await auth.refresh();
    expect(request).toHaveBeenCalledOnce();
    answer.resolve({ user: bob });
    await login;
    expect(scope.store.getState().user).toEqual(bob);
    expect(broadcast).toHaveBeenCalledOnce();
  });
  it('retains a known identity when Redis is unavailable', async () => {
    const { scope, api, auth } = setup();
    scope.accept(0, alice);
    vi.spyOn(api, 'request').mockRejectedValue(new ApiError(503, 10002));
    await expect(auth.refresh()).rejects.toBeInstanceOf(ApiError);
    expect(scope.store.getState().user).toEqual(alice);
    expect(scope.store.getState().status).toBe('authenticated');
  });
  it('does not mistake unavailable initial authentication for a logged-out session', async () => {
    const { scope, api, auth } = setup();
    vi.spyOn(api, 'request').mockRejectedValue(new ApiError(503, 10002));
    await expect(auth.refresh()).rejects.toBeInstanceOf(ApiError);
    expect(scope.store.getState().status).toBe('unavailable');
  });
  it('logout only clears after the server confirms and broadcasts no credentials', async () => {
    const { scope, api, auth, broadcast } = setup();
    scope.accept(0, alice);
    const request = vi
      .spyOn(api, 'request')
      .mockRejectedValueOnce(new ApiError(503, 10002))
      .mockResolvedValueOnce(null);
    await expect(auth.logout()).rejects.toBeInstanceOf(ApiError);
    expect(scope.store.getState().user).toEqual(alice);
    expect(broadcast).not.toHaveBeenCalled();
    await auth.logout();
    expect(scope.store.getState().status).toBe('anonymous');
    expect(broadcast).toHaveBeenCalledWith();
    expect(request).toHaveBeenCalledTimes(2);
  });
});
