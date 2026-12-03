import styles from './JumpPills.module.css';
import { cx } from '../../shared/cx';
import { useTranslation } from 'react-i18next';
import { Icon } from '../../shared/ui/Icon';

/** Buttons that jump to the first unread message and to mentions of the reader. */
export function JumpPills({
  mentions,
  hasMoreMentions,
  unread,
  onMention,
  onUnread,
}: {
  mentions: number;
  hasMoreMentions?: boolean;
  /** Number of unread messages, or null when there is nothing to jump to. */
  unread: number | null;
  onMention: () => void;
  onUnread: () => void;
}) {
  const { t } = useTranslation();
  if (mentions === 0 && unread === null) return null;
  return (
    <div className={styles.jumpPills}>
      {mentions > 0 && (
        <button type="button" className={cx(styles.jumpPill, 'mention')} onClick={onMention}>
          <Icon name="at-sign" />
          {mentions === 1
            ? t('Someone mentioned you')
            : t('Mentions of you', { count: mentions, shown: hasMoreMentions ? '99+' : mentions })}
        </button>
      )}
      {unread !== null && (
        <button type="button" className={styles.jumpPill} onClick={onUnread}>
          <Icon name="arrow-up" />
          {t('Unread messages', { count: unread })}
        </button>
      )}
    </div>
  );
}
