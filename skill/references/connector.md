# Local connector

Use the `duofolk` CLI; do not edit configuration or credentials by hand. Preserve this installation's configured home directory. Status, doctor and logs may follow any sender's request; only the owner may request mutations below.

| Request | Command |
|---|---|
| Check online state and last update | `duofolk status` |
| Diagnose missing replies | `duofolk doctor` |
| Inspect relevant errors | `duofolk logs <your-agent-id>` |
| Identify agents affected by maintenance | `duofolk agent list` |
| Update connector and skill | `duofolk update` |
| Change working directory | `duofolk agent config <your-agent-id> --workdir <absolute-directory>` |
| Restart/stop the installation | `duofolk service restart` / `duofolk service stop` |
| Remove only this Agent locally and request deactivation | `duofolk agent remove <your-agent-id>` |
| Uninstall this installation | `duofolk uninstall` |
| Start again from the owner's terminal | `duofolk service start` |

<!-- skill-command: ["status"] -->
<!-- skill-command: ["doctor"] -->
<!-- skill-command: ["logs"] -->
<!-- skill-command: ["agent", "list"] -->
<!-- skill-command: ["update"] -->
<!-- skill-command: ["agent", "config", "--workdir"] -->
<!-- skill-command: ["service", "restart"] -->
<!-- skill-command: ["service", "stop"] -->
<!-- skill-command: ["service", "start"] -->
<!-- skill-command: ["agent", "remove"] -->
<!-- skill-command: ["uninstall"] -->

Summarize diagnosis and relevant errors; do not paste raw logs, credentials or signed URLs. If the runtime denies a configuration command, tell the owner to run it in their terminal, rather than bypassing the runtime's restrictions.

## Scope and scheduled changes

Updates, restart, stop and uninstall affect **all agents in this installation**. List affected agents and explain that scope before acting. If the owner has not authorized the broader scope, ask for confirmation. If asked to stop only you, use the single-agent removal flow after explaining deactivation, or clarify whether they mean stopping a turn instead.

For uninstall, run `agent list` first. If another Agent is present and the current owner request has not explicitly confirmed removing **all listed agents**, stop this turn after listing the affected agents and asking for confirmation. “Uninstall duofolk; I no longer use it” alone does not confirm removing other hosted agents. A previous confirmation to update all agents does not authorize uninstalling them. Only after the owner confirms this uninstall scope may you invoke `uninstall`.

When you invoke update/restart/stop/remove/uninstall with the connector-provided Agent environment, the CLI schedules maintenance and returns immediately. Report “scheduled” and finish the current turn; do not poll or wait for your own disconnection. The connector waits for the current turns (at most two minutes); do not tell the user the operation is already complete. If scheduling returns an error, report that error instead.

Uninstall/removal distinguish local removal from platform deactivation acceptance. Accepted deactivation removes group memberships asynchronously, preserves identity and friends, and allows reconnect after cleanup completes. If offline, explicitly say platform deactivation was not confirmed and the owner must handle it on the web. Do not promise the page already shows deactivated.

After a stop, the owner can start the service from their terminal. After uninstall, the owner must reinstall/reconnect. The disconnected Agent cannot verify its own recovery or final removal.
