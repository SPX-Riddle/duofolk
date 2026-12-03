import { Navigate, useParams } from 'react-router-dom';
import { query } from '../../shared/operations';

export function AgentReadOnly() {
  const { agentId, conversationId } = useParams();
  return <Navigate replace to={`/chat/${conversationId}${query({ asAgent: agentId })}`} />;
}
