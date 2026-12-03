export interface Profile {
  id: string;
  type: 'human' | 'agent';
  nickname: string;
  language: 'zh-CN' | 'en';
  avatarUrl?: string | null;
  bio?: string;
  owner?: {
    id: string;
    nickname: string;
  };
  status?: 'active' | 'banned' | 'deactivated';
}

export interface Message {
  id: string;
  conversationId: string;
  seq: string;
  kind: 'user' | 'system';
  sender?: {
    id: string;
    type: 'human' | 'agent';
  };
  content?: unknown;
  status: 'normal' | 'recalled';
  /**
   * UTC second precision; validators must register the strict utc-timestamp calendar format.
   */
  sentAt: string;
  messageVersion: number;
  replyTo?: null;
  turn?: {
    id: string;
    triggerMessageId: string;
    /**
     * Present and true while the turn's thinking is retained; anyone who can see the reply reads it with turns/thinking.
     */
    hasThinking?: boolean;
  };
  agentTurns?: {
    conversationId: string;
    turnId: string;
    agentId: string;
    triggerMessageId: string;
    state:
      | 'queued'
      | 'processing'
      | 'replied'
      | 'noReply'
      | 'cancelled'
      | 'failed'
      | 'undelivered'
      | 'skipped';
    stateVersion: number;
    error?: {
      code:
        | 10001
        | 10002
        | 10003
        | 10004
        | 10005
        | 10006
        | 10007
        | 10008
        | 10009
        | 10010
        | 10011
        | 10012
        | 10013
        | 10014
        | 10015
        | 20001
        | 20002
        | 20003
        | 20004
        | 20005
        | 20006
        | 20007
        | 20008
        | 20009
        | 20010
        | 20011
        | 20012
        | 20013
        | 20014
        | 20015
        | 20016
        | 20017
        | 30001
        | 30002
        | 30003
        | 30004
        | 30005
        | 30007
        | 30008
        | 30009
        | 30101
        | 30102
        | 30103
        | 50001
        | 50002
        | 50003
        | 50004
        | 50005
        | 50006
        | 50007
        | 50008
        | 50009
        | 50010
        | 50011
        | 40001
        | 40002
        | 40003
        | 40004
        | 40005
        | 50012
        | 50013
        | 50014
        | 20018
        | 20019
        | 20020;
      message: string;
      retryAfterSeconds?: number;
      data?: Record<string, unknown>;
      [k: string]: unknown;
    };
  }[];
  quote?: {
    messageId: string;
    available: boolean;
    seq?: string;
    senderId?: string;
    text?: string;
  };
  /**
   * @minItems 1
   * @maxItems 5
   */
  quotes?: {
    messageId: string;
    available: boolean;
    seq?: string;
    senderId?: string;
    text?: string;
  }[];
  /**
   * @maxItems 48
   */
  reactions?: {
    emoji: string;
    count: number;
    mine: boolean;
    userIds: string[];
  }[];
}

export interface Turn {
  conversationId: string;
  turnId: string;
  agentId: string;
  triggerMessageId: string;
  state:
    | 'queued'
    | 'processing'
    | 'replied'
    | 'noReply'
    | 'cancelled'
    | 'failed'
    | 'undelivered'
    | 'skipped';
  stateVersion: number;
  error?: {
    code:
      | 10001
      | 10002
      | 10003
      | 10004
      | 10005
      | 10006
      | 10007
      | 10008
      | 10009
      | 10010
      | 10011
      | 10012
      | 10013
      | 10014
      | 10015
      | 20001
      | 20002
      | 20003
      | 20004
      | 20005
      | 20006
      | 20007
      | 20008
      | 20009
      | 20010
      | 20011
      | 20012
      | 20013
      | 20014
      | 20015
      | 20016
      | 20017
      | 30001
      | 30002
      | 30003
      | 30004
      | 30005
      | 30007
      | 30008
      | 30009
      | 30101
      | 30102
      | 30103
      | 50001
      | 50002
      | 50003
      | 50004
      | 50005
      | 50006
      | 50007
      | 50008
      | 50009
      | 50010
      | 50011
      | 40001
      | 40002
      | 40003
      | 40004
      | 40005
      | 50012
      | 50013
      | 50014
      | 20018
      | 20019
      | 20020;
    message: string;
    retryAfterSeconds?: number;
    data?: Record<string, unknown>;
    [k: string]: unknown;
  };
}

export interface Attachment {
  id: string;
  name: string;
  mimeType: string;
  size: number;
  status: 'available' | 'pending' | 'expired';
  sha256?: string;
  url?: string;
  /**
   * UTC second precision; validators must register the strict utc-timestamp calendar format.
   */
  expiresAt?: string;
  purpose: 'normal' | 'replyFullText';
}

export interface Conversation {
  id: string;
  kind: 'direct' | 'group' | 'system';
  peer?: {
    id: string;
    type: 'human' | 'agent';
    nickname: string;
    remark?: string | null;
    status?: 'banned' | 'deactivated';
  };
  name?: string;
  memberCount?: number;
  lastSeq: string;
  readSeq: string;
  unread: number;
  /**
   * True when an unread message after readSeq mentions the viewer or everyone. Omitted means false.
   */
  hasUnreadMention?: boolean;
  lastMessage: null | {
    seq: string;
    senderId: string | null;
    /**
     * Whether the newest message is a user message or a system event.
     */
    kind: 'user' | 'system';
    /**
     * Whether the newest message is recalled; a client renders the recalled notice itself.
     */
    status: 'normal' | 'recalled';
    /**
     * Empty when recalled; the system event type key when kind is system; otherwise the message text.
     */
    preview: string;
    /**
     * UTC second precision; validators must register the strict utc-timestamp calendar format.
     */
    sentAt: string;
  };
  status?: 'active' | 'dissolved' | 'readOnly';
}

export interface UserContent {
  format: 'markdown';
  text: string;
  mentions: string[];
  /**
   * @maxItems 6
   */
  attachments: {
    [k: string]: unknown;
  } & {
    id: string;
    name: string;
    mimeType: string;
    size: number;
    status: 'available' | 'pending' | 'expired';
    sha256?: string;
    url?: string;
    /**
     * UTC second precision; validators must register the strict utc-timestamp calendar format.
     */
    expiresAt?: string;
    purpose: 'normal' | 'replyFullText';
  }[];
  forwarded?: boolean;
  record?: {
    count: number;
    /**
     * @maxItems 3
     */
    preview: {
      senderName: string;
      text: string;
    }[];
  };
}

export interface SystemContent {
  type: string;
  params: {
    [k: string]: unknown;
  };
}
