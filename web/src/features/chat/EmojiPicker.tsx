import styles from './EmojiPicker.module.css';
import { useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Icon } from '../../shared/ui/Icon';
import { emojiGroups, loadEmoji, matchesEmoji, reactionEmoji, type EmojiEntry } from './emoji';

type Section = { key: string; label: string; items: { emoji: string; label: string }[] };

/** Full Unicode emoji picker with search and category tabs, used by the message composer. */
export function EmojiPicker({ onPick }: { onPick: (emoji: string) => void }) {
  const { t, i18n } = useTranslation();
  const [entries, setEntries] = useState<EmojiEntry[]>();
  const [failed, setFailed] = useState(false);
  const [filter, setFilter] = useState('');
  const [active, setActive] = useState('frequent');
  const scroller = useRef<HTMLDivElement>(null);
  const search = useRef<HTMLInputElement>(null);
  useEffect(() => {
    let live = true;
    loadEmoji(i18n.language).then(
      (value) => live && setEntries(value),
      () => live && setFailed(true),
    );
    return () => {
      live = false;
    };
  }, [i18n.language]);
  useEffect(() => {
    // Touch keyboards would cover the grid, so only pointer devices start in the search field.
    if (window.matchMedia?.('(pointer: fine)').matches) search.current?.focus();
  }, []);
  const labels = useMemo(
    () => new Map((entries ?? []).map((entry) => [entry.emoji, entry.label])),
    [entries],
  );
  const needle = filter.trim().toLocaleLowerCase();
  const sections: Section[] = needle
    ? [
        {
          key: 'results',
          label: t('Search results'),
          items: (entries ?? []).filter((entry) => matchesEmoji(entry, needle)),
        },
      ]
    : [
        {
          key: 'frequent',
          label: t('emoji.frequent'),
          items: reactionEmoji.map((emoji) => ({ emoji, label: labels.get(emoji) ?? emoji })),
        },
        ...emojiGroups.map((section) => ({
          key: String(section.group),
          label: t(section.label),
          items: (entries ?? []).filter((entry) => entry.group === section.group),
        })),
      ];
  const jump = (key: string) => {
    const target = scroller.current?.querySelector<HTMLElement>(`[data-section="${key}"]`);
    if (scroller.current && target) scroller.current.scrollTop = target.offsetTop;
    setActive(key);
  };
  return (
    <div className={styles.emojiPanel} role="group" aria-label={t('Emoji')}>
      <label className={styles.emojiSearch}>
        <Icon name="search" />
        <input
          ref={search}
          value={filter}
          aria-label={t('Search emoji')}
          placeholder={t('Search emoji')}
          onChange={(event) => setFilter(event.target.value)}
        />
      </label>
      {!needle && (
        <div className={styles.emojiTabs}>
          {[{ key: 'frequent', icon: '⭐', label: 'emoji.frequent' }, ...emojiGroups].map(
            (section) => {
              const key = 'group' in section ? String(section.group) : section.key;
              return (
                <button
                  type="button"
                  key={key}
                  aria-label={t(section.label)}
                  title={t(section.label)}
                  aria-pressed={active === key}
                  onClick={() => jump(key)}
                >
                  {section.icon}
                </button>
              );
            },
          )}
        </div>
      )}
      <div
        className={styles.emojiScroll}
        ref={scroller}
        onScroll={(event) => {
          if (needle) return;
          const top = event.currentTarget.scrollTop + 8;
          let current = 'frequent';
          for (const node of event.currentTarget.querySelectorAll<HTMLElement>('[data-section]'))
            if (node.offsetTop <= top) current = node.dataset.section!;
          setActive(current);
        }}
      >
        {sections.map((section) => (
          <section key={section.key} data-section={section.key}>
            <h3>{section.label}</h3>
            {section.items.length ? (
              <div className="emoji-grid">
                {section.items.map((item) => (
                  <button
                    type="button"
                    key={item.emoji}
                    aria-label={item.label}
                    title={item.label}
                    onClick={() => onPick(item.emoji)}
                  >
                    {item.emoji}
                  </button>
                ))}
              </div>
            ) : (
              <p className={styles.emojiNote}>
                {failed
                  ? t('Emoji could not be loaded')
                  : entries
                    ? t('No matching emoji')
                    : t('app.loading')}
              </p>
            )}
          </section>
        ))}
      </div>
    </div>
  );
}
