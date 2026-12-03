import { createContext, useContext } from 'react';
import type { Message } from '../../shared/protocol/common';
import type { ForwardTarget } from './ForwardMessages';

type Interactions = {
  active?: string;
  activate: (id?: string) => void;
  /** Messages quoted by the next send, in the order they were picked. */
  quotes: Message[];
  reply: (message: Message) => void;
  unquote: (id?: string) => void;
  selection: string[] | null;
  select: (id: string) => void;
  cancelSelection: () => void;
  forward: (source: ForwardTarget) => void;
};
/** Matches the protocol's quoteMessageIds limit. */
export const MAX_QUOTES = 5;
export const MessageInteractionsContext = createContext<Interactions | null>(null);
export const useMessageInteractions = () => useContext(MessageInteractionsContext);
