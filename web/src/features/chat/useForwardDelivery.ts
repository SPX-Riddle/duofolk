import { endpoints } from '../../shared/endpoints';
import { useRef, useState } from 'react';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import type { Conversation } from '../../shared/protocol/common';

import type { Delivery, ForwardTarget, Recipient } from './forwardTypes';

/** Sends the forwarded messages to every selected recipient and tracks each delivery for retries. */
export function useForwardDelivery(
  source: ForwardTarget,
  selected: Recipient[],
  note: string,
  onClose: (sent?: boolean) => void,
) {
  const runtime = useRuntime();
  const ready = useStore(runtime.ui, (state) => state.connection.status === 'ready');
  const [busy, setBusy] = useState(false);
  const [deliveries, setDeliveries] = useState<Delivery[]>();
  const lock = useRef(false);
  const send = async () => {
    if (lock.current || !ready || !selected.length) return;
    lock.current = true;
    setBusy(true);
    const generation = runtime.scope.generation;
    const next: Delivery[] = (
      deliveries ??
      selected.map((recipient) => ({ recipient, requests: [], status: 'pending' as const }))
    ).map((delivery) => ({ ...delivery, requests: [...delivery.requests] }));
    setDeliveries([...next]);
    for (const delivery of next) {
      if (!runtime.scope.current(generation)) break;
      if (delivery.status === 'sent') continue;
      delivery.status = 'pending';
      delivery.error = undefined;
      setDeliveries([...next]);
      try {
        const destination =
          delivery.recipient.conversation ??
          (
            await runtime.api.request<Conversation>(
              endpoints.conversations.direct(delivery.recipient.peer!),
            )
          ).id;
        const batches =
          source.mode === 'merged' ? [source.messageIds] : source.messageIds.map((id) => [id]);
        for (let index = 0; index < batches.length; index++) {
          if (!runtime.scope.current(generation)) throw new Error('Session changed');
          let key = delivery.requests[index];
          if (!key) {
            key = runtime.chat.send(
              destination,
              {
                format: 'markdown',
                text: index === 0 ? note : '',
                mentions: [],
                attachmentIds: [],
                forward: {
                  conversationId: source.conversationId,
                  messageIds: batches[index],
                  mode: source.mode,
                },
              },
              true,
            );
            delivery.requests[index] = key;
          } else if (!runtime.chat.store.getState().accepted[key]) runtime.chat.resend(key);
          await runtime.chat.waitForSend(key);
        }
        delivery.status = 'sent';
      } catch (error) {
        delivery.status = 'failed';
        delivery.error = error;
      }
      if (runtime.scope.current(generation)) setDeliveries([...next]);
    }
    lock.current = false;
    setBusy(false);
    // Everything delivered: close at once; partial failures stay open for a retry.
    if (runtime.scope.current(generation) && next.every((delivery) => delivery.status === 'sent'))
      onClose(true);
  };
  const complete = deliveries?.every((delivery) => delivery.status === 'sent');
  return { deliveries, busy, ready, send, complete };
}
