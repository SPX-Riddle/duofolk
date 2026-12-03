import type { ConversationsReactionRequest } from '../../shared/protocol/http';

type ReactionEmoji = ConversationsReactionRequest['emoji'];

/** Display order of the 48 reactions accepted by the protocol; also the "frequent" picker row. */
// prettier-ignore
export const reactionEmoji = [
  '👍', '❤️', '😂', '😊', '🎉', '🙏', '👏', '🔥',
  '🙂', '😄', '😁', '🤣', '😅', '😉', '😍', '🥰',
  '😎', '🤗', '🥳', '🤔', '😮', '😱', '🤯', '😴',
  '😢', '😭', '🥺', '😡', '🙈', '👀', '💯', '✨',
  '👋', '💪', '🙌', '👌', '🤝', '👎', '✅', '❌',
  '⭐', '🚀', '💡', '☕', '🎂', '🎁', '💔', '🌿',
] as const satisfies readonly ReactionEmoji[];

export type EmojiEntry = { emoji: string; label: string; tags: string[]; group: number };

/** Emojibase group numbers shown as picker sections; group 2 only holds skin-tone components. */
export const emojiGroups = [
  { group: 0, icon: '😀', label: 'emoji.smileys' },
  { group: 1, icon: '👋', label: 'emoji.people' },
  { group: 3, icon: '🐻', label: 'emoji.animals' },
  { group: 4, icon: '🍎', label: 'emoji.food' },
  { group: 5, icon: '✈️', label: 'emoji.travel' },
  { group: 6, icon: '⚽', label: 'emoji.activities' },
  { group: 7, icon: '💡', label: 'emoji.objects' },
  { group: 8, icon: '🔣', label: 'emoji.symbols' },
  { group: 9, icon: '🏳️', label: 'emoji.flags' },
] as const;

type CompactEmoji = {
  group?: number;
  hexcode: string;
  label: string;
  tags?: string[];
  unicode: string;
};

// Emoji 16.0 and later are still missing from many system fonts and would render as boxes.
const UNSUPPORTED_VERSIONS = ['16', '17', '18'];
const loaded = new Map<string, Promise<EmojiEntry[]>>();

/** Loads the bundled Unicode emoji list once per interface language; no network service is involved. */
export function loadEmoji(language: string) {
  const locale = language.startsWith('zh') ? 'zh' : 'en';
  let entries = loaded.get(locale);
  if (!entries) {
    entries = Promise.all([
      locale === 'zh'
        ? import('emojibase-data/zh/compact.json')
        : import('emojibase-data/en/compact.json'),
      import('emojibase-data/versions/emoji.json'),
    ]).then(([data, versions]) => {
      const table = versions.default as Record<string, string[]>;
      const hidden = new Set(UNSUPPORTED_VERSIONS.flatMap((version) => table[version] ?? []));
      return (data.default as unknown as CompactEmoji[])
        .filter(
          (item) =>
            item.group !== undefined &&
            emojiGroups.some((section) => section.group === item.group) &&
            !hidden.has(item.hexcode),
        )
        .map((item) => ({
          emoji: item.unicode,
          label: item.label,
          tags: item.tags ?? [],
          group: item.group!,
        }));
    });
    entries.catch(() => loaded.delete(locale));
    loaded.set(locale, entries);
  }
  return entries;
}

export function matchesEmoji(entry: EmojiEntry, needle: string) {
  return (
    entry.emoji === needle ||
    entry.label.toLocaleLowerCase().includes(needle) ||
    entry.tags.some((tag) => tag.toLocaleLowerCase().includes(needle))
  );
}
