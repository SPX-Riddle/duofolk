import { useEffect, useRef, useState } from 'react';
import { intervals } from '../../shared/intervals';
import { copyText } from '../../shared/clipboard';
import { Icon } from '../../shared/ui/Icon';

export function CopyButton({
  value,
  label,
  onError,
}: {
  value: string;
  label: string;
  onError: (e: unknown) => void;
}) {
  const [copied, setCopied] = useState(false);
  const timer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(timer.current), []);
  return (
    <button
      type="button"
      className="copy-button"
      aria-label={label}
      onClick={() => {
        void copyText(value)
          .then(() => {
            setCopied(true);
            window.clearTimeout(timer.current);
            timer.current = window.setTimeout(() => setCopied(false), intervals.successFeedback);
          })
          .catch(onError);
      }}
    >
      <Icon name={copied ? 'check' : 'copy'} />
    </button>
  );
}
