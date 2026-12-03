import { query } from '../../shared/operations';

// Every HTTP path the admin console calls.
type Params = Parameters<typeof query>[0];
const api = '/api/admin/v1';

export const adminEndpoints = {
  me: `${api}/me`,
  myPassword: `${api}/me/password`,
  login: `${api}/auth/login`,
  logout: `${api}/auth/logout`,
  operation: (id: string) => `${api}/operations/${id}`,

  admins: (params?: Params) => `${api}/admins${params ? query(params) : ''}`,
  admin: (id: string) => `${api}/admins/${id}`,
  adminPassword: (id: string) => `${api}/admins/${id}/password`,
  adminResetPassword: (id: string) => `${api}/admins/${id}/reset-password`,

  inviteCodes: (params?: Params) => `${api}/invite-codes${params ? query(params) : ''}`,
  voidInviteCodes: `${api}/invite-codes/void`,

  users: (params: Params) => `${api}/users${query(params)}`,
  user: (id: string, params?: Params) => `${api}/users/${id}${params ? query(params) : ''}`,
  userAction: (id: string, action: string) => `${api}/users/${id}/${action}`,
  userWarning: (id: string, warningId: string) => `${api}/users/${id}/warnings/${warningId}`,
};
