import type { Conversation, Message, Turn } from './common';

interface WebAuthExpired {
  type: 'authExpired';
  id?: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    reason: 'sessionExpired' | 'accountBanned';
  };
}

interface WebCancelTurnAccepted {
  type: 'cancelTurnAccepted';
  id?: string;
  replyTo: string;
  seq?: string;
  data: {
    conversationId: string;
    turnId: string;
    stateVersion: number;
    state: Turn['state'];
  };
}

interface WebCancelTurn {
  type: 'cancelTurn';
  id: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    conversationId: string;
    turnId: string;
    reason: 'senderRequested';
  };
}

interface WebError {
  type: 'error';
  id?: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    code: number;
    message: string;
    retryAfterSeconds?: number;
    data?: Record<string, unknown>;
    [k: string]: unknown;
  };
}

interface WebHello {
  type: 'hello';
  id?: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    protocol: string;
    client: {
      name: string;
      version: string;
    };
    /**
     * The last event number this page applied, when it reconnects.
     */
    inboxSeq?: string;
  };
}

/** One change for one person, numbered by their inboxSeq (common/inbox-event.schema.json). */
export interface WebInboxEventData {
  /**
   * Starts at 1 and increases by one per event across all conversations and tabs.
   */
  inboxSeq: string;
  kind:
    | 'messageCreated'
    | 'messageUpdated'
    | 'messageRemoved'
    | 'read'
    | 'hidden'
    | 'conversationUpdated'
    | 'turnUpdated';
  conversationId: string;
  /**
   * The message as the receiver sees it; a synchronized event omits it when the receiver can no longer see it.
   */
  message?: Message;
  /**
   * Present on the sender's own messageCreated, so the tab that sent it matches its local bubble.
   */
  clientRequestId?: string;
  messageId?: string;
  readSeq?: string;
  /** read: the viewer's unread messages after readSeq, counted by the server, at most 100. */
  unread?: number;
  hiddenAtSeq?: string;
  /**
   * conversationUpdated: the viewer's current summary, null when the viewer is no longer a member.
   * messageCreated: the summary as of this message, only on the first message the viewer can see in it.
   */
  conversation?: Conversation | null;
  /**
   * Omitted in a synchronized event when the turn is no longer visible.
   */
  turn?: Turn;
  turnId?: string;
}

interface WebInboxEvent {
  type: 'inboxEvent';
  id?: string;
  replyTo?: string | null;
  seq?: string;
  data: WebInboxEventData;
}

interface WebInboxSynced {
  type: 'inboxSynced';
  id?: string;
  replyTo: string;
  seq?: string;
  data: {
    /**
     * The newest event number; after resetRequired, the client reloads and starts from it.
     */
    inboxSeq: string;
    /**
     * @maxItems 200
     */
    events: WebInboxEventData[];
    hasMore: boolean;
    resetRequired: boolean;
  };
}

interface WebMarkRead {
  type: 'markRead';
  id: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    conversationId: string;
    seq: string;
  };
}

interface WebMessageAccepted {
  type: 'messageAccepted';
  id?: string;
  replyTo: string;
  seq?: string;
  data: {
    clientRequestId: string;
    receipt: {
      messageId: string;
      seq: string;
      /**
       * UTC second precision; validators must register the strict utc-timestamp calendar format.
       */
      sentAt: string;
    };
  };
}

interface WebMessageRejected {
  type: 'messageRejected';
  id?: string;
  replyTo: string;
  seq?: string;
  data: {
    clientRequestId: string;
    error: {
      code: number;
      message: string;
      retryAfterSeconds?: number;
      data?: Record<string, unknown>;
      [k: string]: unknown;
    };
  };
}

interface WebPing {
  type: 'ping';
  id?: string;
  replyTo?: string | null;
  seq?: string;
  data: Record<string, never>;
}

interface WebPong {
  type: 'pong';
  id?: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    /**
     * The newest event number; a page that is behind synchronizes.
     */
    inboxSeq: string;
  };
}

interface WebPresence {
  type: 'presence';
  id?: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    userId: string;
    state: 'online' | 'offline';
  };
}

interface WebReadMarked {
  type: 'readMarked';
  id?: string;
  replyTo: string;
  seq?: string;
  data: {
    conversationId: string;
    readSeq: string;
  };
}

export interface WebSendMessage {
  type: 'sendMessage';
  id: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    conversationId: string;
    clientRequestId: string;
    /**
     * UTC second precision; validators must register the strict utc-timestamp calendar format.
     */
    requestCreatedAt: string;
    content: {
      format: 'markdown';
      text: string;
      mentions: string[];
      /**
       * @maxItems 5
       */
      attachmentIds: string[];
      quoteMessageId?: string;
      /**
       * @minItems 1
       * @maxItems 5
       */
      quoteMessageIds?: string[];
      forward?: {
        conversationId: string;
        /**
         * @minItems 1
         * @maxItems 50
         */
        messageIds: string[];
        mode: 'individual' | 'merged';
      };
    };
  };
}

export interface WebSyncInbox {
  type: 'syncInbox';
  id: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    afterSeq: string;
    /**
     * @maximum 200
     */
    limit?: number;
  };
}

export interface WebTurnStream {
  type: 'turnStream';
  id?: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    conversationId: string;
    turnId: string;
    agentId: string;
    triggerMessageId: string;
    streamType: 'reply' | 'thinking';
    reset?: boolean;
    streamSeq: string;
    operation: 'append' | 'replace';
    text: string;
  };
}

export interface WebWelcome {
  type: 'welcome';
  id?: string;
  replyTo?: string | null;
  seq?: string;
  data: {
    protocol: string;
    connectionId: string;
    features: string[];
    limits: {
      maxFrameBytes: number;
      pingIntervalSeconds: number;
      idleTimeoutSeconds: number;
      maxTextCodePoints: number;
      maxAttachments: number;
      maxFullTextAttachments: number;
      maxFileBytes: number;
      /**
       * No longer used: the client does not reconcile on a timer.
       */
      webSyncIntervalSeconds: number;
    };
    time: {
      wireTimeZone: 'UTC';
      displayTimeZone: string;
      /**
       * UTC second precision; validators must register the strict utc-timestamp calendar format.
       */
      serverTime: string;
    };
    /**
     * The newest event number of this person.
     */
    inboxSeq: string;
  };
}

export type ProtocolFrame =
  | WebAuthExpired
  | WebCancelTurnAccepted
  | WebCancelTurn
  | WebError
  | WebHello
  | WebInboxEvent
  | WebInboxSynced
  | WebMarkRead
  | WebMessageAccepted
  | WebMessageRejected
  | WebPing
  | WebPong
  | WebPresence
  | WebReadMarked
  | WebSendMessage
  | WebSyncInbox
  | WebTurnStream
  | WebWelcome;
