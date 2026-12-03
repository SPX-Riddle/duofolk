import { Icon } from './Icon';

/** Marks an Agent next to its name. */
export function AiTag() {
  return (
    <span className="ai-badge">
      <Icon name="sparkle" />
      AI
    </span>
  );
}
