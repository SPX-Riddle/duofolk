// Checks the production bundle; runs after `pnpm build` and is skipped when dist/ is absent.
import { existsSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

const dist = resolve(process.cwd(), 'dist');
type Chunk = { file: string; isEntry?: boolean; imports?: string[] };

describe.skipIf(!existsSync(resolve(dist, '.vite/manifest.json')))('production bundle', () => {
  const read = (path: string) => readFileSync(resolve(dist, path), 'utf8');
  const manifest = () => JSON.parse(read('.vite/manifest.json')) as Record<string, Chunk>;

  it('resolves resources through the runtime base path placeholder', () => {
    const html = read('index.html');
    expect(html).toContain('__DUOFOLK_BASE_PATH__/config.js');
    expect(html).toContain('__DUOFOLK_BASE_PATH__/assets/');
    expect(html).not.toMatch(/(src|href)="\/assets\//);
  });

  it('loads languages and the admin console lazily', () => {
    const chunks = manifest();
    const keys = Object.keys(chunks);
    expect(keys.some((key) => key.endsWith('/en.json'))).toBe(true);
    expect(keys.some((key) => key.endsWith('/zh-CN.json'))).toBe(true);
    expect(keys.some((key) => key.includes('features/admin/AdminApp'))).toBe(true);
    const eager = new Set<string>();
    const visit = (key: string) => {
      if (eager.has(key)) return;
      eager.add(key);
      for (const imported of chunks[key]?.imports ?? []) visit(imported);
    };
    visit(keys.find((key) => chunks[key].isEntry)!);
    for (const key of eager) {
      expect(key, 'admin code is eagerly imported').not.toContain('features/admin/');
      expect(read(chunks[key].file), key).not.toContain('/api/admin/v1/');
    }
  });
});
