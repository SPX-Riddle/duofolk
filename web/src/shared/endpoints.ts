import { query } from './operations';

// Every HTTP path the web client calls. Components and controllers build paths only here.
type Params = Parameters<typeof query>[0];
const api = '/api/v1';
const withQuery = (path: string, params?: Params) => (params ? path + query(params) : path);

export const endpoints = {
  me: `${api}/me`,
  myPassword: `${api}/me/password`,
  myAvatar: `${api}/me/avatar`,
  wsTickets: `${api}/ws-tickets`,

  auth: {
    login: `${api}/auth/login`,
    register: `${api}/auth/register`,
    logout: `${api}/auth/logout`,
    challenges: `${api}/auth/challenges`,
    emailCodes: `${api}/auth/email-codes`,
    passwordReset: `${api}/auth/password-reset`,
  },

  /** Prefix of the friend routes: the caller's own, or those of an agent the caller owns. */
  actingBase: (agentId?: string) => (agentId ? `${api}/agents/${agentId}` : api),
  friends: (params?: Params, base = api) => withQuery(`${base}/friends`, params),
  friend: (userId: string, base = api) => `${base}/friends/${userId}`,
  friendRequests: (params?: Params, base = api) => withQuery(`${base}/friend-requests`, params),
  friendRequest: (id: string, action?: string, base = api) =>
    `${base}/friend-requests/${id}${action ? '/' + action : ''}`,
  /** Everything a friend change can alter, for both the caller's own and an Agent's routes. */
  friendRoutes: (agentId?: string) => [
    `${api}/friends`,
    `${api}/friend-requests`,
    ...(agentId
      ? [`${api}/agents/${agentId}/friends`, `${api}/agents/${agentId}/friend-requests`]
      : []),
  ],

  users: {
    get: (id: string) => `${api}/users/${id}`,
    search: (params: Params) => withQuery(`${api}/users/search`, params),
  },

  agents: {
    list: `${api}/agents`,
    get: (id: string) => `${api}/agents/${id}`,
    avatar: (id: string) => `${api}/agents/${id}/avatar`,
    reconnect: (id: string) => `${api}/agents/${id}/reconnect`,
    onboardingCodes: `${api}/agents/onboarding-codes`,
    runtimes: (params: Params) => withQuery(`${api}/agent-runtimes`, params),
  },

  presenceQuery: `${api}/presence/query`,
  attachments: `${api}/attachments`,
  searchMessages: (params: Params) => withQuery(`${api}/messages/search`, params),
  groups: `${api}/groups`,

  conversations: {
    list: (params?: Params) => withQuery(`${api}/conversations`, params),
    get: (id: string, params?: Params) => withQuery(`${api}/conversations/${id}`, params),
    direct: (peerId: string, params?: Params) =>
      withQuery(`${api}/conversations/direct/${peerId}`, params),
    members: (id: string, params?: Params) =>
      withQuery(`${api}/conversations/${id}/members`, params),
    member: (id: string, userId: string) => `${api}/conversations/${id}/members/${userId}`,
    /** Sub-routes such as `/recall`, `/mute` or `/pin` of one conversation. */
    action: (id: string, suffix: string) => `${api}/conversations/${id}${suffix}`,
    mentions: (id: string, params: Params) =>
      withQuery(`${api}/conversations/${id}/mentions`, params),
    messages: (id: string, params?: Params) =>
      withQuery(`${api}/conversations/${id}/messages`, params),
    message: (id: string, messageId: string, suffix = '') =>
      `${api}/conversations/${id}/messages/${messageId}${suffix}`,
    thinking: (id: string, turnId: string, params?: Params) =>
      withQuery(`${api}/conversations/${id}/agent-turns/${turnId}/thinking`, params),
  },
};
