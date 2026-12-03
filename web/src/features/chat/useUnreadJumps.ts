import { endpoints } from '../../shared/endpoints';
import { useCallback, useState } from 'react';
import type { ConversationsMentionsData } from '../../shared/protocol/http';
import { useQuery } from '@tanstack/react-query';
import { useRuntime } from '../../app/context';
import { sequence, type TimelineEntry } from './model';
import type { Message } from '../../shared/protocol/common';
import type { RefObject } from 'react';

/** Unread messages and mentions that the reader has not seen yet, for the jump buttons. */
export function useUnreadJumps(
  id: string,
  group: boolean,
  entry: { readSeq: string; unread: number; mention: boolean } | null,
  /** The rendered rows, indexed like the virtual list's `data-index`. */
  rows: TimelineEntry[],
  parent: RefObject<HTMLDivElement | null>,
) {
  const runtime = useRuntime();
  const mentionList = useQuery({
    queryKey: [runtime.scope.generation, 'unread-mentions', id, entry?.readSeq],
    enabled: group && !!entry?.mention,
    staleTime: Infinity,
    gcTime: 0,
    queryFn: () =>
      runtime.api.request<ConversationsMentionsData>(
        endpoints.conversations.mentions(id, { afterSeq: entry!.readSeq, limit: 100 }),
      ),
  });
  const [seen, setSeen] = useState<Set<string>>(() => new Set());
  const [unreadSeen, setUnreadSeen] = useState(false);
  const pendingMentions = (mentionList.data?.items ?? []).filter(
    (mention) => !seen.has(mention.messageId),
  );
  const firstUnread = entry && entry.unread > 0 ? (BigInt(entry.readSeq) + 1n).toString() : null;
  // Messages that have been on screen no longer need a jump button.
  const review = useCallback(() => {
    const element = parent.current;
    if (!element || !entry) return;
    const box = element.getBoundingClientRect();
    const visible = [...element.querySelectorAll<HTMLElement>('[data-index]')]
      .filter((node) => {
        const rect = node.getBoundingClientRect();
        return rect.bottom > box.top && rect.top < box.bottom;
      })
      .map((node) => rows[Number(node.dataset.index)]?.message)
      .filter((message): message is Message => !!message);
    if (!visible.length) return;
    const shown = new Set(visible.map((message) => message.id));
    if (firstUnread && sequence(visible[0].seq, firstUnread) <= 0) setUnreadSeen(true);
    const fresh = (mentionList.data?.items ?? []).filter(
      (mention) => shown.has(mention.messageId) && !seen.has(mention.messageId),
    );
    if (fresh.length)
      setSeen((old) => new Set([...old, ...fresh.map((mention) => mention.messageId)]));
  }, [entry, firstUnread, mentionList.data, rows, parent, seen]);
  return { mentionList, pendingMentions, firstUnread, unreadSeen, setUnreadSeen, setSeen, review };
}
