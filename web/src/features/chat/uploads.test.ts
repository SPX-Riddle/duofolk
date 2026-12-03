import { it, expect, vi } from 'vitest';
import { uploadFile } from './uploads';
import { ApiClient } from '../../shared/api';
import { SessionScope } from '../../shared/session';
it('rejects oversized files before hashing or requesting an upload URL', async () => {
  const api = new ApiClient(new SessionScope());
  const request = vi.spyOn(api, 'request');
  const arrayBuffer = vi.fn();
  const file = { size: 20 * 1024 * 1024 + 1, arrayBuffer } as unknown as File;
  await expect(
    uploadFile(api, '1', file, new AbortController().signal, () => {}),
  ).rejects.toMatchObject({ code: 30101 });
  expect(request).not.toHaveBeenCalled();
  expect(arrayBuffer).not.toHaveBeenCalled();
});
it('does not start an upload after cancellation before hashing', async () => {
  const api = new ApiClient(new SessionScope());
  const request = vi.spyOn(api, 'request');
  const arrayBuffer = vi.fn();
  const file = { size: 5, arrayBuffer } as unknown as File;
  const abort = new AbortController();
  abort.abort();
  await expect(uploadFile(api, '1', file, abort.signal, () => {})).rejects.toThrow();
  expect(arrayBuffer).not.toHaveBeenCalled();
  expect(request).not.toHaveBeenCalled();
});
