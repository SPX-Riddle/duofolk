import { it, expect } from 'vitest';
import { fileUrl } from './operations';
it('maps this instance signed file endpoints through the configured prefix without changing signatures', () => {
  const url = fileUrl(
    'http://backend.example/old/api/v1/attachments/1/2/content?capability=abc',
    'http://backend.example/old',
    '/nested/chat',
  );
  expect(url).toBe(location.origin + '/nested/chat/api/v1/attachments/1/2/content?capability=abc');
});
it('preserves direct object-store URLs and unrelated routes', () => {
  expect(
    fileUrl('https://store.example/object?signature=abc', 'http://backend.example', '/chat'),
  ).toBe('https://store.example/object?signature=abc');
  expect(fileUrl('http://backend.example/api/v1/me', 'http://backend.example', '/chat')).toBe(
    'http://backend.example/api/v1/me',
  );
  expect(fileUrl('javascript:alert(1)')).toBeUndefined();
});
it('maps avatar URLs of every stored image format', () => {
  for (const extension of ['png', 'jpg', 'webp'])
    expect(
      fileUrl(
        `http://backend.example/files/avatars/ab12.${extension}`,
        'http://backend.example',
        '/chat',
      ),
    ).toBe(`${location.origin}/chat/files/avatars/ab12.${extension}`);
  expect(
    fileUrl('http://backend.example/files/avatars/ab12.svg', 'http://backend.example', '/chat'),
  ).toBe('http://backend.example/files/avatars/ab12.svg');
});
