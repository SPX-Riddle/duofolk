import { type ReactNode } from 'react';
import type { ConversationsMembersData, FriendsListData } from '../../../shared/protocol/http';

export type Member = ConversationsMembersData['items'][number];

export type Friend = FriendsListData['items'][number];

export type Presence = 'online' | 'offline' | 'unknown';

export const NAME_LIMIT = 32;

export const REMARK_LIMIT = 20;

export const length = (value: string) => Array.from(value).length;

export type SearchRender = (close: () => void, trigger: ReactNode) => ReactNode;

export type Modal =
  { kind: 'remove'; member: Member } | { kind: 'leave' | 'dissolve' | 'hide' | 'reset' | 'invite' };
