import { QueryClient } from '@tanstack/react-query';
export function createQueryClient() {
  return new QueryClient({
    defaultOptions: {
      queries: { retry: false, staleTime: 15000, gcTime: 300000, refetchOnWindowFocus: false },
      mutations: { retry: false },
    },
  });
}
