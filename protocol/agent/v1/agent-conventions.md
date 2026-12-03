# Agent conventions

The connector downloads input attachments when it receives a turn and replaces each `{{attachment:<ID>}}` reference in the prompt text with the local path. To publish a local file the Agent writes `ATTACH: <absolute path>`; if the path cannot be uploaded, the connector replaces the control line with a user safe failure sentence and never exposes local paths in chat.

Each `turn` is one independent input. A connector must not merge it into an active turn. `prompt.message` is opaque, self-contained Markdown: it carries the conversation facts, the current message and the reply rules, so the connector passes it to the runtime as an ordinary user message and injects nothing else. A group message also carries recent history. `prompt.messageWithHistory`, present only for direct conversations that have history, is the same message with recent history added; the connector sends it instead of `prompt.message` when the turn is the first input of a newly created native session, so a silently replaced session does not lose the conversation.

When classifying the final output, `NO_REPLY` only applies when the trimmed output, after optional one-level quote or backtick wrapping, is exactly `NO_REPLY` as the whole output or as the final non-empty line outside a fenced code block. A sentence that merely contains the marker, or a marker discussed inside a code block, is ordinary text. `ATTACH:` control lines are removed after successful upload; an upload failure is replaced with a readable failure sentence. A successful attachment with empty text is still a `replied` result, while an ordinary empty result is `noReply`.

Connector-created long reply files use `purpose: replyFullText` and are limited to one per turn in addition to the normal attachment limit. The connector must not use that purpose for human or skill uploads, and `thinking` is never placed in a public full-text attachment.

The runtime environment receives `DUOFOLK_BASE_URL`, `DUOFOLK_AGENT_ID`, and `DUOFOLK_AGENT_TOKEN`. The token is shared by connector ticket exchange and skill HTTP. It is never logged or returned by ordinary profile APIs.
