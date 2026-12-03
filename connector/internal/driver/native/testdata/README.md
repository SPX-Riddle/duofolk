# Native structural recordings

Captured on macOS arm64 on 2026-11-03 using `tools/compat --live --recording`.
Versions: Codex 0.158.0, Claude Code 2.1.272, pi 0.87.1, OpenCode 1.18.33,
OpenClaw 2026.9.3, and DSH 0.2.1-rc.2. Captured the same way later: CodeBuddy
Code 2.186.0, Qwen Code 0.28.6, Kimi Code 2.8.0 and GitHub Copilot CLI 1.0.116
on 2026-11-26; Kilo Code CLI 7.8.32, Goose 1.61.1, Mistral Vibe 3.1.5,
Hermes Agent 0.19.0 and Cursor CLI 2026.11.22 on 2026-11-27. All but CodeBuddy
and Cursor used a model from a custom OpenAI-compatible provider; Cursor used
its own Auto model. The Copilot recording keeps the remapped `messageId` of
message chunks. The Goose, Hermes and Cursor recordings contain a restricted
turn recorded before each was limited to full mode.

These are real protocol recordings with a strict structural allowlist. Original
text, paths, model/provider names, credentials, account details and identifiers
are removed. Text is replaced with numbered placeholders; identifiers are
consistently remapped. Timing, ordering, event categories, phases and completion
states are retained. They are not raw payloads or synthetic model conversations.

The replay tests feed a recorded turn through each real driver and check final
text selection, activity classification and provider failure handling. The pi
recording includes an upstream provider failure; replaying that failure
successfully does **not** mean live pi compatibility passed.

Recordings do not replace authentication, permission enforcement, image
recognition, restart, cancellation or OS acceptance tests.
