import { createHash } from 'node:crypto';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { sha256Fallback, sha256Hex } from './sha256';

function toBuffer(text: string): ArrayBuffer {
  const bytes = new TextEncoder().encode(text);
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
}

afterEach(() => {
  vi.restoreAllMocks();
});

describe('sha256Hex', () => {
  it('matches standard SHA-256 vectors in the pure-JS fallback', () => {
    expect(sha256Fallback(new Uint8Array(0))).toBe(
      'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855',
    );
    expect(sha256Fallback(new TextEncoder().encode('abc'))).toBe(
      'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad',
    );
  });

  it('matches node:crypto across block padding boundaries and multi-block payloads', () => {
    for (const length of [1, 55, 56, 63, 64, 65, 119, 120, 128, 1024]) {
      const bytes = new Uint8Array(length);
      for (let i = 0; i < length; i++) bytes[i] = (i * 31 + 17) & 0xff;
      const expected = createHash('sha256').update(bytes).digest('hex');
      expect(sha256Fallback(bytes)).toBe(expected);
    }
  });

  it('falls back when crypto.subtle is unavailable on plain HTTP origins', async () => {
    const originalSubtle = crypto.subtle;
    Object.defineProperty(crypto, 'subtle', { configurable: true, value: undefined });
    try {
      await expect(sha256Hex(toBuffer('duofolk attachment'))).resolves.toBe(
        createHash('sha256').update('duofolk attachment').digest('hex'),
      );
    } finally {
      Object.defineProperty(crypto, 'subtle', { configurable: true, value: originalSubtle });
    }
  });
});
