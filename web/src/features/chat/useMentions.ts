import { useCallback, useLayoutEffect, useRef, useState, type RefObject } from 'react';
import { useStore } from 'zustand';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import type { Profile } from '../../shared/protocol/common';
import { mentionRanges } from '../../shared/markdown/mentions';
import { useDismiss } from '../../shared/ui/useDismiss';
import { useDisplayName } from '../../shared/displayName';

/** The draft text, the people mentioned in it and the picker that adds them. */
export function useMentions({
  conversationId: id,
  text,
  members,
  input,
}: {
  conversationId: string;
  text: string;
  members: Profile[];
  input: RefObject<HTMLTextAreaElement | null>;
}) {
  const { t } = useTranslation();
  const nameOf = useDisplayName();
  const runtime = useRuntime();
  const user = useStore(runtime.scope.store, (state) => state.user);
  const [mentions, setMentions] = useState<{ id: string; label: string }[]>([]);
  const [filter, setFilter] = useState('');
  const mentionRoot = useRef<HTMLDivElement>(null);
  const [mentionOpen, setMentionOpen] = useState(false);
  // Index of a typed "@" that opened the picker; null when it was opened from the toolbar.
  const [mentionAt, setMentionAt] = useState<number | null>(null);
  const [mentionActive, setMentionActive] = useState(0);
  const [mentionEnd, setMentionEnd] = useState(0);
  const closeMention = useCallback(() => {
    setMentionOpen(false);
    setMentionAt(null);
    setFilter('');
  }, []);
  useDismiss(mentionRoot, mentionOpen, closeMention);
  // Caret to restore once React has written an edited value, so fast typing lands in place.
  const pendingCaretRef = useRef<number | null>(null);
  useLayoutEffect(() => {
    if (pendingCaretRef.current === null || !input.current) return;
    input.current.setSelectionRange(pendingCaretRef.current, pendingCaretRef.current);
    pendingCaretRef.current = null;
  }, [text, input]);
  const update = (value: string) => {
    runtime.chat.draft(id, value);
    setMentions((old) => old.filter((m) => mentionRanges(value, [m]).length));
  };
  const mentionQuery =
    mentionAt === null ? filter : text.slice(mentionAt + 1, Math.max(mentionAt + 1, mentionEnd));
  const candidates = [
    { id: 'all', nickname: t('Everyone'), type: 'all' as const, avatarUrl: undefined },
    ...members.filter((member) => member.id !== user?.id),
  ].filter((m) =>
    `${m.nickname} ${nameOf(m)}`.toLowerCase().includes(mentionQuery.trim().toLowerCase()),
  );
  const insertMention = (member: { id: string; nickname: string }) => {
    const caret = input.current?.selectionStart ?? text.length;
    const start = mentionAt ?? caret;
    const end = mentionAt === null ? (input.current?.selectionEnd ?? caret) : caret;
    const before = text.slice(0, start),
      after = text.slice(end);
    // A mention is always separated from the surrounding text by spaces.
    const lead = before && !/\s$/.test(before) ? ' ' : '';
    const label = `@${member.nickname}`;
    const next = before + lead + label + (after.startsWith(' ') ? '' : ' ') + after;
    const position = before.length + lead.length + label.length + 1;
    update(next);
    setMentions((old) => [...old.filter((v) => v.id !== member.id), { id: member.id, label }]);
    closeMention();
    input.current?.focus();
    pendingCaretRef.current = position;
  };
  const keepMentionOpen = (value: string, caret: number) => {
    if (mentionAt === null) return;
    const query = value.slice(mentionAt + 1, caret);
    // Leaving the "@" or typing a space keeps what was typed as plain text.
    const names = members.flatMap((member) => [member.nickname, nameOf(member)]);
    const matches = [t('Everyone'), ...names].some((name) =>
      name.toLowerCase().includes(query.trim().toLowerCase()),
    );
    if (value[mentionAt] !== '@' || caret <= mentionAt || /\s/.test(query) || !matches)
      closeMention();
    else if (caret !== mentionEnd) {
      // The query changed, so the first match is highlighted again.
      setMentionEnd(caret);
      setMentionActive(0);
    }
  };
  return {
    mentions,
    setMentions,
    filter,
    setFilter,
    mentionRoot,
    mentionOpen,
    setMentionOpen,
    mentionAt,
    setMentionAt,
    mentionActive,
    setMentionActive,
    setMentionEnd,
    closeMention,
    candidates,
    insertMention,
    keepMentionOpen,
    update,
    pendingCaretRef,
  };
}
