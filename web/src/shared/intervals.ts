/** Polling and display durations in milliseconds. */
export const intervals = {
  /** Lists and profiles that refresh while the page is visible. */
  poll: 30_000,
  /** Agent-perspective conversations, details, members and history: nothing is pushed for them. */
  agentView: 10_000,
  /** Conversation-level data that changes less often. */
  slowPoll: 60_000,
  /** Admin operation progress. */
  operationPoll: 3_000,
  /** How long a success message or a copy confirmation stays visible. */
  successFeedback: 3_000,
  /** How long an error message stays visible. */
  errorFeedback: 6_000,
};
