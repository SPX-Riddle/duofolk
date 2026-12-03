import styles from './EmojiTool.module.css';
import { useCallback, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Icon } from '../../shared/ui/Icon';
import { useDismiss } from '../../shared/ui/useDismiss';
import { EmojiPicker } from './EmojiPicker';

/** Toolbar button that opens the emoji picker and hands the chosen emoji to the composer. */
export function EmojiTool({ onPick }: { onPick: (emoji: string) => void }) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const close = useCallback(() => setOpen(false), []);
  useDismiss(root, open, close);
  return (
    <div className={styles.emojiTool} ref={root}>
      <button
        type="button"
        className="composer-icon"
        aria-label={t('Emoji')}
        data-tooltip={t('Emoji')}
        onClick={() => setOpen((value) => !value)}
      >
        <Icon name="smile" />
      </button>
      {open && (
        <div className="emoji-picker">
          <EmojiPicker
            onPick={(emoji) => {
              onPick(emoji);
              setOpen(false);
            }}
          />
        </div>
      )}
    </div>
  );
}
