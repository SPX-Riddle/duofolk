import styles from './MentionPanel.module.css';
import { AiTag } from '../../shared/ui/AiTag';
import { cx } from '../../shared/cx';
import { useTranslation } from 'react-i18next';
import { Icon } from '../../shared/ui/Icon';
import { useDisplayName } from '../../shared/displayName';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';

export type MentionCandidate = {
  id: string;
  nickname: string;
  type: 'all' | 'human' | 'agent';
  avatarUrl?: string | null;
};

/** Member picker opened by the toolbar button or by typing "@". */
export function MentionPanel({
  searchable,
  filter,
  candidates,
  active,
  onFilter,
  onActive,
  onInsert,
}: {
  /** The toolbar opened the picker, so it has its own search field; a typed "@" filters in place. */
  searchable: boolean;
  filter: string;
  candidates: MentionCandidate[];
  active: number;
  onFilter: (value: string) => void;
  onActive: (index: number) => void;
  onInsert: (member: MentionCandidate) => void;
}) {
  const { t } = useTranslation();
  const nameOf = useDisplayName();
  return (
    <div className={styles.mentionPanel} role="group" aria-label={t('Mention someone')}>
      <p className={styles.mentionTitle}>{t('Mention someone')}</p>
      {searchable && (
        <label className={styles.mentionSearch}>
          <Icon name="search" />
          <input
            // eslint-disable-next-line jsx-a11y/no-autofocus -- focus follows the action that opened this field
            autoFocus
            aria-label={t('Search members')}
            placeholder={t('Search members')}
            value={filter}
            onChange={(e) => {
              onFilter(e.target.value);
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.nativeEvent.isComposing && candidates.length) {
                e.preventDefault();
                onInsert(candidates[Math.min(active, candidates.length - 1)]);
              }
            }}
          />
        </label>
      )}
      <div className={styles.mentionList} role="listbox" aria-label={t('Mention someone')}>
        {candidates.map((m, index) => (
          <button
            type="button"
            key={m.id}
            role="option"
            aria-selected={index === active}
            className={cx(styles.mentionRow, index === active ? 'active' : '')}
            onPointerDown={(e) => e.preventDefault()}
            onMouseEnter={() => onActive(index)}
            onClick={() => onInsert(m)}
          >
            <IdentityAvatar
              nickname={m.nickname}
              avatarUrl={m.avatarUrl}
              kind={m.type === 'all' ? 'group' : m.type}
            />
            {/* The remark only helps pick; the inserted @mention keeps the nickname. */}
            <span>{nameOf(m)}</span>
            {m.type === 'agent' && <AiTag />}
          </button>
        ))}
        {!candidates.length && <p className={styles.mentionEmpty}>{t('No matching members')}</p>}
      </div>
    </div>
  );
}
