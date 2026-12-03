import { useEffect, useLayoutEffect, useRef, useState } from 'react';

/**
 * Open state of the details drawer: it stays mounted briefly after closing so it can slide out,
 * closes on an outside press, and hides the messages from assistive tech on phones.
 */
export function useDrawer(onShow: () => void) {
  const [open, setOpen] = useState(false);
  const [mounted, setMounted] = useState(false);
  const [top, setTop] = useState(0);
  const panel = useRef<HTMLElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const close = (restoreFocus = true) => {
    setOpen(false);
    if (restoreFocus) requestAnimationFrame(() => trigger.current?.focus());
  };
  const show = () => {
    onShow();
    setMounted(true);
    setOpen(true);
  };
  const closeRef = useRef(close);
  useEffect(() => {
    closeRef.current = close;
  });
  useLayoutEffect(() => {
    if (!mounted) return;
    // The drawer opens below the room header so the "…" toggle stays visible.
    const header = panel.current?.parentElement?.querySelector<HTMLElement>('.room-header');
    if (header) setTop(header.offsetTop + header.offsetHeight);
  }, [mounted]);
  useEffect(() => {
    if (open || !mounted) return;
    const timer = setTimeout(() => setMounted(false), 180);
    return () => clearTimeout(timer);
  }, [open, mounted]);
  useEffect(() => {
    if (!open) return;
    panel.current?.focus();
    const outside = (event: PointerEvent) => {
      const target = event.target as HTMLElement;
      if (
        panel.current?.contains(target) ||
        trigger.current?.contains(target) ||
        target.closest?.('[role="dialog"], .dialog-overlay, [role="status"], [role="alert"]')
      )
        return;
      closeRef.current(false);
    };
    document.addEventListener('pointerdown', outside);
    if (!window.matchMedia?.('(max-width: 767px)').matches)
      return () => document.removeEventListener('pointerdown', outside);
    // On phones the drawer covers the messages, so they must not stay reachable underneath.
    const hidden = [...(panel.current?.parentElement?.children ?? [])].filter(
      (node): node is HTMLElement =>
        node instanceof HTMLElement &&
        node !== panel.current &&
        node !== trigger.current &&
        !node.classList.contains('room-header'),
    );
    hidden.forEach((node) => (node.inert = true));
    return () => {
      document.removeEventListener('pointerdown', outside);
      hidden.forEach((node) => (node.inert = false));
    };
  }, [open]);
  return { open, mounted, top, panel, trigger, close, show };
}
