import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Icon } from '../ui/Icon';
import { copyText } from '../clipboard';

/** How long the copy button shows its check mark. */
const COPIED_MS = 1500;

export default function CodeBlock({ text, language }: { text: string; language: string }) {
  const { t } = useTranslation();
  const [html, setHtml] = useState<string>();
  const [copied, setCopied] = useState(false);
  const reset = useRef<ReturnType<typeof setTimeout>>(undefined);
  useEffect(() => () => clearTimeout(reset.current), []);
  useEffect(() => {
    let active = true;
    void import('highlight.js/lib/common').then(({ default: hljs }) => {
      if (active && hljs.getLanguage(language))
        setHtml(hljs.highlight(text, { language, ignoreIllegals: true }).value);
    });
    return () => {
      active = false;
    };
  }, [text, language]);
  return (
    <div className="code-block">
      <div className="code-block-head">
        <span>{language}</span>
        <button
          type="button"
          className={copied ? 'copied' : undefined}
          aria-label={t(copied ? 'Copied' : 'Copy')}
          data-tooltip={t(copied ? 'Copied' : 'Copy')}
          onClick={() => {
            void copyText(text)
              .then(() => {
                setCopied(true);
                clearTimeout(reset.current);
                reset.current = setTimeout(() => setCopied(false), COPIED_MS);
              })
              .catch(() => setCopied(false));
          }}
        >
          <Icon name={copied ? 'check' : 'copy'} />
        </button>
      </div>
      <pre>{html ? <code dangerouslySetInnerHTML={{ __html: html }} /> : <code>{text}</code>}</pre>
    </div>
  );
}
