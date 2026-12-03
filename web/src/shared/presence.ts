import type { QueryClient } from '@tanstack/react-query';
import type { AgentsRuntimesData, PresenceQueryData } from './protocol/http';
import { endpoints } from './endpoints';

const runtimePath = endpoints.agents.runtimes({ agentIds: '' }).split('?')[0];

/** Applies a pushed presence change to every answer currently showing that user. */
export function applyPresence(queries: QueryClient, userId: string, online: boolean) {
  queries.setQueriesData<PresenceQueryData>(
    {
      predicate: (query) =>
        query.queryKey.some((part) => part === 'presence' || part === 'peer-presence'),
    },
    (data) =>
      data && {
        ...data,
        items: data.items.map((item) => (item.userId === userId ? { ...item, online } : item)),
      },
  );
  queries.setQueriesData<AgentsRuntimesData>(
    {
      predicate: (query) =>
        query.queryKey.includes('runtimes') ||
        query.queryKey.some((part) => typeof part === 'string' && part.startsWith(runtimePath)),
    },
    (data) => data?.map((item) => (item.agentId === userId ? { ...item, online } : item)),
  );
}
