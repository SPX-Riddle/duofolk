import { expect, it } from 'vitest';
import { createQueryClient } from './query';
import { applyPresence } from './presence';

it('updates presence and Agent runtime answers for the pushed user', () => {
  const queries = createQueryClient();
  queries.setQueryData([1, 'peer-presence', '9'], {
    items: [
      { userId: '9', online: false },
      { userId: '10', online: false },
    ],
  });
  queries.setQueryData(
    [1, 'runtimes', '9'],
    [
      { agentId: '9', online: false, runtimeStatus: null },
      { agentId: '10', online: false, runtimeStatus: null },
    ],
  );
  queries.setQueryData(
    [1, '/api/v1/agent-runtimes?agentIds=9'],
    [{ agentId: '9', online: false, runtimeStatus: null }],
  );

  applyPresence(queries, '9', true);

  expect(queries.getQueryData([1, 'peer-presence', '9'])).toMatchObject({
    items: [
      { userId: '9', online: true },
      { userId: '10', online: false },
    ],
  });
  expect(queries.getQueryData([1, 'runtimes', '9'])).toMatchObject([
    { agentId: '9', online: true },
    { agentId: '10', online: false },
  ]);
  expect(queries.getQueryData([1, '/api/v1/agent-runtimes?agentIds=9'])).toMatchObject([
    { agentId: '9', online: true },
  ]);
});
