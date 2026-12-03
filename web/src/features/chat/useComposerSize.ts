import { useLayoutEffect, useRef, useState } from 'react';

// The chosen height lasts for this page session; only the interface language is persisted.
let rememberedHeight: number | undefined;

/** Composer size limits for the current room height; phones size to content only. */
function composerBounds(roomHeight: number) {
  const phone = typeof window !== 'undefined' && window.matchMedia?.('(max-width: 767px)').matches;
  const room = roomHeight || 640;
  if (phone) return { resizable: false, min: 96, initial: 96, max: Math.round(room * 0.45) };
  const max = Math.max(160, Math.round(room * 0.55));
  // Starts at one line beside the send button and grows with the text; dragging sets a taller floor.
  return { resizable: true, min: 88, initial: 88, max };
}

/** Height of the composer: grows with the text up to a limit and can be set by the user. */
export function useComposerSize() {
  const root = useRef<HTMLDivElement>(null);
  const body = useRef<HTMLDivElement>(null);
  const input = useRef<HTMLTextAreaElement>(null);
  const [base, setBase] = useState<number | undefined>(rememberedHeight);
  const [roomHeight, setRoomHeight] = useState(0);
  useLayoutEffect(() => {
    const room = root.current?.closest('.room');
    if (!room) return;
    const observer = new ResizeObserver(() => setRoomHeight(room.clientHeight));
    observer.observe(room);
    setRoomHeight(room.clientHeight);
    return () => observer.disconnect();
  }, []);
  const bounds = composerBounds(roomHeight);
  useLayoutEffect(() => {
    const box = root.current,
      scroll = body.current,
      field = input.current;
    if (!box || !scroll || !field) return;
    // Measure inside the composer only: changing its outer height, even briefly, would resize
    // the timeline and make the browser clamp its scroll position away from the newest message.
    const extras =
      field.getBoundingClientRect().top - scroll.getBoundingClientRect().top + scroll.scrollTop;
    field.style.minHeight = '0px';
    field.style.height = '0px';
    const content = field.scrollHeight;
    field.style.minHeight = '';
    const chrome = box.offsetHeight - scroll.clientHeight;
    const floor = bounds.resizable ? Math.max(base ?? bounds.initial, bounds.min) : bounds.min;
    const height = `${Math.min(bounds.max, Math.max(floor, chrome + extras + content))}px`;
    if (box.style.height !== height) box.style.height = height;
    field.style.height = `${Math.max(content, scroll.clientHeight - extras)}px`;
  });
  const resize = (next: number) => {
    const value = Math.round(Math.min(bounds.max, Math.max(bounds.min, next)));
    rememberedHeight = value;
    setBase(value);
  };
  const reset = () => {
    rememberedHeight = undefined;
    setBase(undefined);
  };
  return { root, body, input, bounds, resize, reset };
}
