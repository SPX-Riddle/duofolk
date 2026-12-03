import styles from './MentionTool.module.css';
import type { ReactNode, RefObject } from 'react';
import { useTranslation } from 'react-i18next';
import { Icon } from '../../shared/ui/Icon';

/** Toolbar button that toggles the mention picker, which is passed as children while open. */
export function MentionTool({
  rootRef,
  open,
  onToggle,
  children,
}: {
  rootRef: RefObject<HTMLDivElement | null>;
  open: boolean;
  onToggle: () => void;
  children: ReactNode;
}) {
  const { t } = useTranslation();
  return (
    <div className={styles.mentionTool} ref={rootRef}>
      <button
        type="button"
        className="composer-icon"
        aria-label={t('Mention someone')}
        aria-expanded={open}
        data-tooltip={t('Mention someone')}
        onClick={onToggle}
      >
        <Icon name="at-sign" />
      </button>
      {open && children}
    </div>
  );
}
