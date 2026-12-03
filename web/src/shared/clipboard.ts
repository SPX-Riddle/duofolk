/** Clipboard API is unavailable on insecure origins, so retain a selection-based fallback. */
export async function copyText(
  text: string,
  target?: HTMLInputElement | HTMLTextAreaElement,
): Promise<void> {
  if (window.isSecureContext !== false && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text);
      return;
    } catch {
      // Fall through for browsers that expose the API but deny it outside secure contexts.
    }
  }
  if (!copyFromSelection(text, target)) throw new Error('Clipboard copy failed');
}

function copyFromSelection(text: string, target?: HTMLInputElement | HTMLTextAreaElement) {
  const previousFocus = document.activeElement;
  const selection = document.getSelection();
  const ranges = selection
    ? Array.from({ length: selection.rangeCount }, (_, index) => selection.getRangeAt(index))
    : [];
  const reuseTarget = target?.value === text;
  const field = reuseTarget ? target : document.createElement('textarea');
  if (!reuseTarget) {
    field.value = text;
    field.setAttribute('aria-hidden', 'true');
    field.tabIndex = -1;
    Object.assign(field.style, {
      position: 'fixed',
      left: '0',
      top: '0',
      opacity: '0',
      pointerEvents: 'none',
    });
    const dialog =
      previousFocus instanceof Element ? previousFocus.closest('[role="dialog"]') : undefined;
    (dialog ?? document.body).append(field);
  }
  field.focus({ preventScroll: true });
  field.select();
  field.setSelectionRange(0, field.value.length);
  let copied = false;
  try {
    copied = document.execCommand?.('copy') ?? false;
  } catch {
    copied = false;
  } finally {
    if (!reuseTarget) field.remove();
    selection?.removeAllRanges();
    for (const range of ranges) selection?.addRange(range);
    if (previousFocus instanceof HTMLElement) previousFocus.focus({ preventScroll: true });
  }
  return copied;
}
