export type ForwardTarget = {
  conversationId: string;
  messageIds: string[];
  mode: 'individual' | 'merged';
};
export type Recipient = {
  key: string;
  name: string;
  peer?: string;
  conversation?: string;
  agent?: boolean;
  group?: boolean;
};
export type Delivery = {
  recipient: Recipient;
  requests: string[];
  status: 'pending' | 'sent' | 'failed';
  error?: unknown;
};
