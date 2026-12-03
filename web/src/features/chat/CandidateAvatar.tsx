import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';

export type Candidate = {
  id: string;
  nickname: string;
  original: string;
  avatarUrl?: string | null;
  type: string;
};

export function CandidateAvatar({ candidate }: { candidate: Candidate }) {
  return (
    <IdentityAvatar
      nickname={candidate.nickname}
      avatarUrl={candidate.avatarUrl}
      kind={candidate.type === 'agent' ? 'agent' : 'human'}
    />
  );
}
