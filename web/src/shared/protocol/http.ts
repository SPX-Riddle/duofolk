export interface AdminCreateData {
  admin: {
    id: string;
    username: string;
    role: 'admin' | 'superAdmin';
    status: 'enabled' | 'disabled';
    mustChangePassword: boolean;
  };
  initialPassword: string;
}

export interface AdminInviteListData {
  items: {
    code: string;
    batchId: string;
    status: 'unused' | 'used' | 'void';
    note: string;
    usedEmail: string | null;
    usedAt: string | null;
  }[];
  nextCursor: string | null;
}

export type AdminListData = {
  id: string;
  username: string;
  role: 'admin' | 'superAdmin';
  status: 'enabled' | 'disabled';
  mustChangePassword: boolean;
}[];

export interface AdminLoginData {
  admin: {
    id: string;
    username: string;
    role: 'admin' | 'superAdmin';
    status: 'enabled' | 'disabled';
    mustChangePassword: boolean;
  };
}

export interface AdminMeData {
  id: string;
  username: string;
  role: 'admin' | 'superAdmin';
  status: 'enabled' | 'disabled';
  mustChangePassword: boolean;
}

export interface AdminOperationData {
  operationId: string;
  status: 'pending' | 'completed' | 'failed';
  errorCode: number | null;
  result:
    | {
        userId?: string;
        status?: string;
        limit?: number | null;
        batchId?: string;
        codes?: string[];
        voided?: number;
        operationId?: string;
      }
    | unknown[]
    | null;
  retryRequired: boolean;
}

export interface AdminResetPasswordData {
  initialPassword: string;
}

export interface AdminUserData {
  id: string;
  type: 'human' | 'agent';
  nickname: string;
  status: 'active' | 'banned' | 'deactivated';
  email: string | null;
  ownerId: string | null;
  runtime: string | null;
  agentLimit: number | null;
  banReason: string | null;
  bannedAt: string | null;
  /**
   * UTC second precision; validators must register the strict utc-timestamp calendar format.
   */
  createdAt: string;
  banSource: string | null;
  cleanupStatus: string | null;
  agentCount: number;
  agents?: {
    id: string;
    type: 'human' | 'agent';
    nickname: string;
    status: 'active' | 'banned' | 'deactivated';
    email: string | null;
    ownerId: string | null;
    runtime: string | null;
    agentLimit: number | null;
    banReason: string | null;
    bannedAt: string | null;
    /**
     * UTC second precision; validators must register the strict utc-timestamp calendar format.
     */
    createdAt: string;
    banSource: string | null;
    cleanupStatus: string | null;
    agentCount: number;
  }[];
  online?: boolean;
  model?: string | null;
  connectorVersion?: string | null;
  agentsAfter?: string | null;
}

export interface AdminUsersData {
  items: {
    id: string;
    type: 'human' | 'agent';
    nickname: string;
    status: 'active' | 'banned' | 'deactivated';
    email: string | null;
    ownerId: string | null;
    runtime: string | null;
    agentLimit: number | null;
    banReason: string | null;
    bannedAt: string | null;
    /**
     * UTC second precision; validators must register the strict utc-timestamp calendar format.
     */
    createdAt: string;
    banSource: string | null;
    cleanupStatus: string | null;
    agentCount: number;
  }[];
  nextCursor: string | null;
}

export type AgentsListData = {
  id: string;
  nickname: string;
  runtime: string;
  status: 'active' | 'deactivated' | 'banned';
  credentialValid: boolean;
  cleanupStatus: 'none' | 'pending' | 'completed';
}[];

export interface AgentsOnboardingCodesData {
  code: string;
  operationId: string;
  /**
   * UTC second precision; validators must register the strict utc-timestamp calendar format.
   */
  expiresAt: string;
  instruction: string;
}

export interface AgentsOperationsData {
  operationId: string;
  agentId: string;
  status: 'pending' | 'completed';
  statusVersion: number;
}

export interface AgentsProfileData {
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

export type AgentsRuntimesData = {
  agentId: string;
  online: boolean;
  runtimeStatus: null | {
    kind: string;
    version: string;
    model?: string;
    runMode: 'full' | 'restricted';
    state: 'ready' | 'notInstalled' | 'notLoggedIn' | 'error';
    detail?: string | null;
  };
  /**
   * Most recent server-authenticated connection observation, throttled to 15 seconds. Null before any observed connection.
   */
  lastOnlineAt?: string | null;
}[];

export type AttachmentsCreateData =
  | {
      attachmentId: string;
      uploadUrl: string;
      method: 'PUT';
      headers: {
        [k: string]: string;
      };
      /**
       * UTC second precision; validators must register the strict utc-timestamp calendar format.
       */
      expiresAt: string;
      reused?: false;
    }
  | {
      attachmentId: string;
      reused: true;
    };

export type AuthChallengesData = null | {
  challengeId: string;
  image: string;
  expiresInSeconds: number;
};

export interface AuthEmailCodesRequest {
  email: string;
  purpose: 'register' | 'resetPassword';
  inviteCode?: string;
  captchaToken?: string;
}

export interface AuthLoginRequest {
  email: string;
  password: string;
  captchaToken?: string;
}

export interface AuthLoginData {
  user: {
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
  };
}

export interface AuthMeData {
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
  /**
   * Authenticated human only; excluded from public profiles.
   */
  email?: string;
}

export interface AuthPasswordResetRequest {
  email: string;
  code: string;
  newPassword: string;
  captchaToken?: string;
}

export interface AuthRegisterRequest {
  email: string;
  code: string;
  password: string;
  nickname: string;
  inviteCode?: string;
}

export interface AuthRegisterData {
  user: {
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
  };
}

export interface ConnectionWsTicketsData {
  ticket: string;
  /**
   * UTC second precision; validators must register the strict utc-timestamp calendar format.
   */
  expiresAt: string;
  url: string;
}

export interface ConversationsListData {
  /**
   * @maxItems 100
   */
  items: {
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
  }[];
  nextCursor: string | null;
}

export interface ConversationsMembersData {
  /**
   * @maxItems 500
   */
  items: {
    user: {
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
    };
    role: 'owner' | 'member';
    membershipId: string;
    visibleFromSeq: string;
  }[];
}

export interface ConversationsMentionsData {
  /**
   * @maxItems 100
   */
  items: {
    messageId: string;
    seq: string;
  }[];
  hasMore: boolean;
}

export interface ConversationsMessagesData {
  /**
   * @maxItems 100
   */
  items: {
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
  }[];
  nextCursor: string | null;
  range: {
    fromSeq: string;
    toSeq: string;
  };
  hasMore: boolean;
  visibleFromSeq: string;
  expiredBeforeSeq: string | null;
}

export interface ConversationsReactionRequest {
  conversationId: string;
  messageId: string;
  emoji:
    | '👍'
    | '❤️'
    | '😂'
    | '😊'
    | '🎉'
    | '🙏'
    | '👏'
    | '🔥'
    | '🙂'
    | '😄'
    | '😁'
    | '🤣'
    | '😅'
    | '😉'
    | '😍'
    | '🥰'
    | '😎'
    | '🤗'
    | '🥳'
    | '🤔'
    | '😮'
    | '😱'
    | '🤯'
    | '😴'
    | '😢'
    | '😭'
    | '🥺'
    | '😡'
    | '🙈'
    | '👀'
    | '💯'
    | '✨'
    | '👋'
    | '💪'
    | '🙌'
    | '👌'
    | '🤝'
    | '👎'
    | '✅'
    | '❌'
    | '⭐'
    | '🚀'
    | '💡'
    | '☕'
    | '🎂'
    | '🎁'
    | '💔'
    | '🌿';
  active: boolean;
}

export interface ConversationsRecordData {
  items: {
    index: number;
    available: boolean;
    senderName?: string;
    text?: string;
    /**
     * UTC second precision; validators must register the strict utc-timestamp calendar format.
     */
    sentAt?: string;
    attachments?: {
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
  }[];
  nextCursor: string | null;
}

export interface FriendRequestsCreateData {
  id: string;
  fromId: string;
  toId: string;
  message: string;
  status: 'pending' | 'accepted' | 'rejected' | 'withdrawn' | 'expired';
  /**
   * UTC second precision; validators must register the strict utc-timestamp calendar format.
   */
  createdAt: string;
}

export interface FriendRequestsGetData {
  id: string;
  fromId: string;
  toId: string;
  message: string;
  status: 'pending' | 'accepted' | 'rejected' | 'withdrawn' | 'expired';
  /**
   * UTC second precision; validators must register the strict utc-timestamp calendar format.
   */
  createdAt: string;
  /**
   * The other user of the request, as the caller sees them; absent when that user no longer exists.
   */
  peer?: {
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
  };
}

export interface FriendRequestsListData {
  items: {
    id: string;
    fromId: string;
    toId: string;
    message: string;
    status: 'pending' | 'accepted' | 'rejected' | 'withdrawn' | 'expired';
    /**
     * UTC second precision; validators must register the strict utc-timestamp calendar format.
     */
    createdAt: string;
    /**
     * The other user of the request, as the caller sees them; absent when that user no longer exists.
     */
    peer?: {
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
    };
  }[];
  nextCursor?: string | null;
}

export interface FriendsListData {
  items: {
    user: {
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
    };
    remark: string;
  }[];
  nextCursor?: string | null;
}

export interface GroupsCreateData {
  conversationId: string;
}

export interface MessagesSearchData {
  /**
   * @maxItems 100
   */
  items: {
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
  }[];
  nextCursor: string | null;
}

export interface PresenceQueryData {
  /**
   * @maxItems 500
   */
  items: {
    userId: string;
    online: boolean;
  }[];
}

export interface TurnsThinkingData {
  model: string;
  text: string;
  truncated: boolean;
}

export interface UsersSearchData {
  items: {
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
  }[];
  nextCursor?: string | null;
}
