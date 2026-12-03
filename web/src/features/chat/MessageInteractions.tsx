import { useEffect, useState, type ReactNode } from 'react';
import { MessageInteractionsContext as Context, MAX_QUOTES } from './useMessageInteractions';
import { useTranslation } from 'react-i18next';
import type { Message } from '../../shared/protocol/common';
import { Toast } from '../../shared/ui/Toast';
import { ForwardMessages, type ForwardTarget } from './ForwardMessages';

export function MessageInteractions({ children }: { children: ReactNode }) {
  const [active, activate] = useState<string>();
  const [quotes, setQuotes] = useState<Message[]>([]);
  const [selection, setSelection] = useState<string[] | null>(null);
  const [forwarding, forward] = useState<ForwardTarget>();
  const [notice, setNotice] = useState(false);
  const { t } = useTranslation();
  useEffect(() => {
    if (!active) return;
    // The toolbar belongs to one message; pressing anywhere else puts it away.
    const outside = (event: PointerEvent) => {
      const target = event.target as HTMLElement;
      if (target.closest?.(`[data-message-id="${active}"], .message-popover, [role="dialog"]`))
        return;
      activate(undefined);
    };
    document.addEventListener('pointerdown', outside);
    return () => document.removeEventListener('pointerdown', outside);
  }, [active]);
  return (
    <Context.Provider
      value={{
        active,
        activate,
        quotes,
        reply: (message) =>
          setQuotes((old) =>
            old.some((item) => item.id === message.id) || old.length >= MAX_QUOTES
              ? old
              : [...old, message],
          ),
        unquote: (id) => setQuotes((old) => (id ? old.filter((item) => item.id !== id) : [])),
        forward,
        selection,
        select: (id) => {
          activate(undefined);
          setSelection((old) =>
            old?.includes(id) ? old.filter((value) => value !== id) : [...(old ?? []), id],
          );
        },
        cancelSelection: () => setSelection(null),
      }}
    >
      {children}
      {forwarding && (
        <ForwardMessages
          source={forwarding}
          onClose={(sent) => {
            forward(undefined);
            if (!sent) return;
            setSelection(null);
            setNotice(true);
          }}
        />
      )}
      {notice && <Toast kind="success" message={t('Forwarded')} onClose={() => setNotice(false)} />}
    </Context.Provider>
  );
}
