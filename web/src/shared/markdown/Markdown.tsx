import { lazy, Suspense, memo, useMemo, type ReactNode } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkBreaks from 'remark-breaks';
import remarkGfm from 'remark-gfm';
import { remarkMentions } from './mentions';
const textOf = (node: ReactNode): string =>
  typeof node === 'string' || typeof node === 'number'
    ? String(node)
    : Array.isArray(node)
      ? node.map(textOf).join('')
      : '';
const CodeBlock = lazy(() => import('./CodeBlock'));
function safeLink(value: string) {
  return /^(https?:\/\/|mailto:)/i.test(value) ? value : '';
}
export const Markdown = memo(function Markdown({
  text,
  mentions = [],
}: {
  text: string;
  /** `@name` labels to highlight; only names actually mentioned by the message. */
  mentions?: string[];
}) {
  const labels = mentions.join('\n');
  const plugins = useMemo(
    // A line break typed in the composer is a line break in the message, as in other chat apps.
    () => [remarkGfm, remarkBreaks, remarkMentions(labels ? labels.split('\n') : [])],
    [labels],
  );
  return (
    <div className="markdown">
      <ReactMarkdown
        remarkPlugins={plugins}
        urlTransform={safeLink}
        components={{
          a: ({ href, children }) =>
            href ? (
              <a href={href} target="_blank" rel="noopener noreferrer">
                {children}
              </a>
            ) : (
              <span>{children}</span>
            ),
          img: ({ src, alt }) =>
            typeof src === 'string' && safeLink(src) ? (
              <a href={src} target="_blank" rel="noopener noreferrer">
                {alt || src}
              </a>
            ) : (
              <span>{alt}</span>
            ),
          pre: ({ children }) => <div>{children}</div>,
          code: ({ className, children }) => {
            const text = textOf(children);
            return className || text.includes('\n') ? (
              <Suspense
                fallback={
                  <pre>
                    <code>{text}</code>
                  </pre>
                }
              >
                <CodeBlock text={text} language={className?.replace('language-', '') ?? ''} />
              </Suspense>
            ) : (
              <code>{children}</code>
            );
          },
          table: ({ children }) => (
            <div className="table-scroll">
              <table>{children}</table>
            </div>
          ),
        }}
      >
        {text}
      </ReactMarkdown>
    </div>
  );
});
