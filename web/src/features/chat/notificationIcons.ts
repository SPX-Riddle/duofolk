import { Icon } from '../../shared/ui/Icon';

export type IconName = Parameters<typeof Icon>[0]['name'];

export const ICONS: Record<string, IconName> = {
  friendRequestCreated: 'user-plus',
  friendRequestAccepted: 'user-check',
  agentCreated: 'plug',
  agentWarning: 'shield',
  adminWarning: 'shield',
  agentBanned: 'shield',
};
