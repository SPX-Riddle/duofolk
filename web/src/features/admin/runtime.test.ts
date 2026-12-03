import { it, expect, vi } from 'vitest';
import { csvCell, createAdminRuntime } from './runtime';
import { ApiError } from '../../shared/api';
import { deferred } from '../../test/fixtures';
it('escapes spreadsheet formulas and embedded CSV quotes', () => {
  expect(csvCell('=SUM(A1)')).toBe('"\'=SUM(A1)"');
  expect(csvCell('a"b')).toBe('"a""b"');
});
it('retains admin session during authentication outage', async () => {
  const r = createAdminRuntime();
  const admin = {
    id: '1',
    username: 'reviewer',
    role: 'admin' as const,
    status: 'enabled' as const,
    mustChangePassword: false,
  };
  r.store.setState({ admin });
  vi.spyOn(r.api, 'request').mockRejectedValue(new ApiError(503, 10002));
  await r.refresh();
  expect(r.store.getState().admin).toEqual(admin);
});
it('ignores old administrator identity after a new login generation', async () => {
  const r = createAdminRuntime();
  const old = deferred<unknown>();
  vi.spyOn(r.api, 'request').mockReturnValue(old.promise);
  const pending = r.refresh();
  r.scope.begin();
  old.resolve({ id: 'old' });
  await pending;
  expect(r.store.getState().admin).toBeNull();
});
it('changes generation when a missed broadcast reveals a different administrator', async () => {
  const r = createAdminRuntime();
  r.store.setState({
    admin: {
      id: '1',
      username: 'one',
      role: 'admin',
      status: 'enabled',
      mustChangePassword: false,
    },
  });
  const generation = r.scope.generation;
  vi.spyOn(r.api, 'request').mockResolvedValue({
    id: '2',
    username: 'two',
    role: 'superAdmin',
    mustChangePassword: false,
  });
  await r.refresh();
  expect(r.scope.generation).toBe(generation + 1);
  expect(r.store.getState().admin?.id).toBe('2');
});
