# Claude Code / Copilot → Prompt Backup

## One-time setup (all projects, every tool below)

```powershell
mvn -q package -DskipTests                          # once: the setup task lives in the app
node integrations/install-backup-integrations.mjs   # = java -jar target\prompt-store-*.war setup integrations --all
```

(On a PC installed with `PromptBackup-Setup.exe` the wizard does this; see [installer](../../installer/README.md).)
It is idempotent, keeps a `.bak` of every file it changes, and `--remove` undoes it:

| Tool | MCP server | Instructions (back up every turn, notes on request, recall) |
|------|------------|--------------------------------------------------------------|
| Claude Code — CLI, IntelliJ plugin, VS Code | `prompt-backup` for all projects (`claude mcp add --scope user`); its tools pre-approved in `~/.claude/settings.json` (`mcp__prompt-backup`) | `~/.claude/CLAUDE.md` ← [`CLAUDE.md`](CLAUDE.md) |
| GitHub Copilot in VS Code, and with it the Copilot CLI | Copilot's `~/.copilot/mcp-config.json`, and for older VS Code `%APPDATA%\Code\User\mcp.json` | `~/.copilot/copilot-instructions.md` (Agent mode) |
| GitHub Copilot in IntelliJ | `%LOCALAPPDATA%\github-copilot\intellij\mcp.json` | `%LOCALAPPDATA%\github-copilot\intellij\global-copilot-instructions.md` |
| Claude Desktop | `claude_desktop_config.json`, which starts PromptBackup's own bridge | none: add the [saving instruction](../../docs/connect-ai-tools.md#claude-desktop) yourself |
| Codex CLI | `~/.codex/config.toml` (or in `CODEX_HOME`) | `~/.codex/AGENTS.md` (and `AGENTS.override.md` when that has text) |
| Gemini CLI | `~/.gemini/settings.json` (or under `GEMINI_CLI_HOME`) | `~/.gemini/GEMINI.md` (or the file `context.fileName` names) |

It also removes the PromptBackup Stop hook that earlier versions installed (`~/.promptbackup/promptbackup-hook.mjs`
and its entry in `~/.claude/settings.json`).

Where `COPILOT_HOME` is set, Copilot's `mcp-config.json` is the one in that folder, and the instructions go there too.

Then restart Claude Code, Codex CLI and Gemini CLI, reload VS Code (*Developer: Reload Window*), restart IntelliJ, and
quit Claude Desktop (from its icon by the clock) and open it again. In VS Code / IntelliJ, start the `prompt-backup`
server when asked and use **Agent** mode (tools are only offered there).

## How backup works

- Each turn Claude calls `backup_prompt` once with your message and its complete answer, verbatim, then shows that answer;
  workspace = the project folder name, source `claude-code-mcp`. Identical exchanges are deduplicated.
- The instructions live in `CLAUDE.md`, which Claude Code reads at session start — changes apply to new sessions.
- PromptBackup down? The call fails, Claude says once that PromptBackup is offline and carries on; that turn is not
  backed up.

One project only, without the installer: copy [`.mcp.json`](.mcp.json) to the project root, append
[`CLAUDE.md`](CLAUDE.md) to its `CLAUDE.md`, and merge [`settings.json`](settings.json) (tool approvals) into its
`.claude/settings.json`.

## Check it

Ask Claude anything, then open http://localhost:18080 — the exchange appears under the project's workspace. Say
"save that as a note" and it appears under **My Notes**.
