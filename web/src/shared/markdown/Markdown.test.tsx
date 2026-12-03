import { render, screen } from '@testing-library/react';
import { describe, it, expect } from 'vitest';
import { Markdown } from './Markdown';
describe('safe message Markdown', () => {
  it('does not execute HTML, load external images or expose unsafe URLs', () => {
    const { container } = render(
      <Markdown
        text={
          '<script>alert(1)</script>\n<img src=x onerror=alert(1)>\n\n![track](https://evil.example/track)\n[bad](javascript:alert(1))\n[good](https://example.org)'
        }
      />,
    );
    expect(container.querySelector('script,img')).toBeNull();
    expect(container.querySelector('[href^="javascript"]')).toBeNull();
    expect(screen.getByRole('link', { name: 'track' })).toHaveAttribute(
      'rel',
      'noopener noreferrer',
    );
    expect(screen.getByRole('link', { name: 'good' })).toHaveAttribute('target', '_blank');
  });
  it('keeps single line breaks typed in the composer', () => {
    const { container } = render(<Markdown text={'1\n2\n3'} />);
    const paragraph = container.querySelector('p')!;
    expect(paragraph.querySelectorAll('br')).toHaveLength(2);
    expect(paragraph.textContent?.replace(/\s/g, '')).toBe('123');
  });
});
