import { errors } from '../../shared/protocol/constants';
import { useState, useEffect } from 'react';
import { useStore } from 'zustand';
import { ApiError } from '../../shared/api';
import type { AdminRuntime } from './runtime';
export function useAdminData<T>(runtime: AdminRuntime, path: string) {
  const [loaded, setLoaded] = useState<{ path: string; data: T }>(),
    [error, setError] = useState<unknown>(),
    [revision, setRevision] = useState(0);
  const generation = useStore(runtime.store, (s) => s.admin?.id);
  useEffect(() => {
    const abort = new AbortController();
    void runtime.api
      .request<T>(path, { signal: abort.signal })
      .then((data) => {
        if (abort.signal.aborted) return;
        setLoaded({ path, data });
        setError(undefined);
      })
      .catch((error) => {
        if (!abort.signal.aborted) {
          setError(error);
          if (error instanceof ApiError && error.code === errors.PASSWORD_CHANGE_REQUIRED)
            void runtime.refresh();
        }
      });
    return () => abort.abort();
  }, [runtime, path, revision, generation]);
  return {
    data: loaded?.path === path ? loaded.data : undefined,
    error,
    refresh: () => setRevision((n) => n + 1),
  };
}
