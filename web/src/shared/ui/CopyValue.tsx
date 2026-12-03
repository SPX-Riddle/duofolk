import { intervals } from '../intervals';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Toast } from './Toast';
import { copyText } from '../clipboard';

export function CopyValue({ value, label }: { value: string; label: string }) {
  const { t } = useTranslation();
  const [copied, setCopied] = useState(false);
  const [failed, setFailed] = useState(false);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => () => clearTimeout(timer.current), []);
  return (
    <>
      <button
        className="copy-button"
        type="button"
        aria-label={label}
        onClick={() => {
          void copyText(value)
            .then(() => {
              setCopied(true);
              clearTimeout(timer.current);
              timer.current = setTimeout(() => setCopied(false), intervals.successFeedback);
            })
            .catch(() => setFailed(true));
        }}
      >
        {copied ? t('Copied') : '⧉'}
      </button>
      {failed && (
        <Toast
          kind="error"
          message={t('Copy failed; select the full instruction manually.')}
          onClose={() => setFailed(false)}
        />
      )}
    </>
  );
}
