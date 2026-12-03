import type { Profile } from '../../shared/protocol/common';

export type Identity = Pick<Profile, 'id' | 'type' | 'nickname' | 'avatarUrl'>;
