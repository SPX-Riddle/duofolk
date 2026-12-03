import { renderHook, waitFor, act } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { createRuntime } from '../app/runtime';
import { RuntimeContext } from '../app/context';
import { useResource } from './resource';
import { ApiError } from './api';
it('clears protected cached data on access revocation and does not renew sessions on background reconciliation', async () => {
  const runtime = createRuntime();
  const request = vi.spyOn(runtime.api, 'request').mockResolvedValue({ secret: 'protected' });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <RuntimeContext.Provider value={runtime}>
      <QueryClientProvider client={runtime.queries}>{children}</QueryClientProvider>
    </RuntimeContext.Provider>
  );
  const result = renderHook(() => useResource<{ secret: string }>('/api/v1/conversations/1'), {
    wrapper,
  });
  await waitFor(() => expect(result.result.current.data?.secret).toBe('protected'));
  expect(request.mock.calls[0][1]?.active).toBe(true);
  request.mockRejectedValue(new ApiError(200, 30001));
  await act(async () => {
    await runtime.queries.invalidateQueries();
  });
  await waitFor(() => expect(result.result.current.error).toBeInstanceOf(ApiError));
  expect(request.mock.calls[1][1]?.active).toBe(false);
  expect(
    runtime.queries.getQueryData([runtime.scope.generation, '/api/v1/conversations/1']),
  ).toBeNull();
  expect(result.result.current.data).toBeNull();
  runtime.queries.clear();
});
