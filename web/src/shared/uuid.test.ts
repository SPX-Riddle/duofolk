import { expect, test } from 'vitest';
import { randomUUID } from './uuid';

test('randomUUID returns distinct version 4 UUIDs', () => {
  const ids = new Set(Array.from({ length: 100 }, randomUUID));
  expect(ids.size).toBe(100);
  for (const id of ids)
    expect(id).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
});
