type Mention = { id: string; label: string };
type MentionRange = { start: number; end: number; id: string };

const boundary = (character?: string) => character === undefined || /\s/.test(character);

/** Every complete `@name` token in the text: it starts the text or follows whitespace, and ends likewise. */
export function mentionRanges(text: string, mentions: Mention[]): MentionRange[] {
  const ranges: MentionRange[] = [];
  for (const mention of mentions) {
    let index = text.indexOf(mention.label);
    while (index >= 0) {
      const end = index + mention.label.length;
      if (boundary(text[index - 1]) && boundary(text[end]))
        ranges.push({ start: index, end, id: mention.id });
      index = text.indexOf(mention.label, index + 1);
    }
  }
  return ranges
    .sort((a, b) => a.start - b.start || b.end - a.end)
    .filter((range, index, all) => index === 0 || range.start >= all[index - 1].end);
}

/** IDs to send; the protocol allows "all" only on its own, and it already covers everyone. */
export function mentionIds(text: string, mentions: Mention[]) {
  const ids = [...new Set(mentionRanges(text, mentions).map((range) => range.id))];
  return ids.includes('all') ? ['all'] : ids;
}

/** Splits text into plain and mention segments for display. */
export function mentionSegments(text: string, labels: string[]) {
  const ranges = mentionRanges(
    text,
    labels.map((label) => ({ id: label, label })),
  );
  const segments: { text: string; mention: boolean }[] = [];
  let cursor = 0;
  for (const range of ranges) {
    if (range.start > cursor)
      segments.push({ text: text.slice(cursor, range.start), mention: false });
    segments.push({ text: text.slice(range.start, range.end), mention: true });
    cursor = range.end;
  }
  if (cursor < text.length) segments.push({ text: text.slice(cursor), mention: false });
  return segments;
}

type MarkdownNode = {
  type: string;
  value?: string;
  children?: MarkdownNode[];
  data?: { hName: string; hProperties: { className: string[] } };
};

/** Remark plugin that wraps mention tokens in plain text (never in code or links) with a span. */
export function remarkMentions(labels: string[]) {
  return () => (tree: MarkdownNode) => {
    if (!labels.length) return;
    const walk = (node: MarkdownNode) => {
      if (!node.children || node.type === 'link' || node.type === 'linkReference') return;
      node.children = node.children.flatMap((child) => {
        if (child.type !== 'text' || !child.value) {
          walk(child);
          return [child];
        }
        return mentionSegments(child.value, labels).map((segment) =>
          segment.mention
            ? {
                type: 'mention',
                data: { hName: 'span', hProperties: { className: ['mention'] } },
                children: [{ type: 'text', value: segment.text }],
              }
            : { type: 'text', value: segment.text },
        );
      });
    };
    walk(tree);
  };
}
