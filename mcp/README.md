# Connect any agentic tool to Prompt Backup

| File | What it is |
|------|------------|
| `mcp.json` | Registers the MCP server `prompt-backup` (streamable HTTP at `http://localhost:18080/mcp`) in the standard `{ "servers": … }` shape |
| `copilot-instructions-template.md` | Instructions for any agent but GitHub Copilot (Copilot's copy, `../integrations/copilot/.github/copilot-instructions.md`, is the same plus `source` `copilot-mcp`, so Import from VS Code knows its chats): **Workspace** (one per project, root folder name), **Back up every turn** (`backup_prompt`), **My Notes** (only on explicit request: `save_note` / `promote_prompt_to_note`, notebooks via `list_notebooks`), **Recall** (search/get tools) |

Prompt Backup must be running (Windows service `PromptBackup`, or `mvn spring-boot:run` here); it accepts local
connections only. Use streamable HTTP (`"type": "http"`, `/mcp`): it is stateless, so connections survive app
restarts and reconnect cleanly. SSE at `http://localhost:18080/sse` is still served, only for tools that cannot do
streamable HTTP.

## Where the files go

| Tool | MCP config | Instructions (copy `copilot-instructions-template.md`; for GitHub Copilot `integrations/copilot/.github/copilot-instructions.md`) |
|------|------------|---------------------------------------------------------|
| **GitHub Copilot — VS Code** | `.vscode/mcp.json` = `mcp.json` as-is, or *MCP: Open User Configuration* for all workspaces | the Copilot copy into `.github/copilot-instructions.md`, or `~/.copilot/copilot-instructions.md` for all (the PromptBackup setup writes it there) |
| **GitHub Copilot — IntelliJ / JetBrains** | Copilot Chat → Agent mode → tools icon → *Add MCP Tools*: paste `mcp.json` | the Copilot copy into `.github/copilot-instructions.md`, or *Settings → Tools → GitHub Copilot → Customizations → Global* |
| **Claude Code** | `.mcp.json` with `mcpServers` (below), or `claude mcp add --scope user --transport http prompt-backup http://localhost:18080/mcp` | `integrations/claude-code/CLAUDE.md` into `CLAUDE.md` / `~/.claude/CLAUDE.md` — or run `node integrations/install-backup-integrations.mjs` (all projects) |
| **GitHub Copilot CLI** | `~/.copilot/mcp-config.json` with `mcpServers` (below) | the Copilot copy into `~/.copilot/copilot-instructions.md` |
| **Cursor** | `.cursor/mcp.json` / `~/.cursor/mcp.json` with `mcpServers` (below) | `.cursor/rules/prompt-backup.mdc` or `AGENTS.md` |
| **Windsurf** | `~/.codeium/windsurf/mcp_config.json`: `{"mcpServers": {"prompt-backup": {"serverUrl": "http://localhost:18080/mcp"}}}` | `.windsurfrules` |
| **Gemini CLI** | `~/.gemini/settings.json`: `{"mcpServers": {"prompt-backup": {"httpUrl": "http://localhost:18080/mcp"}}}` | `GEMINI.md` |
| **Claude Desktop** | Done by the PromptBackup setup: `mcpServers` in `claude_desktop_config.json` (`%APPDATA%\Claude`, or `%LOCALAPPDATA%\Claude-Data\<package>` for the Microsoft Store app) starts PromptBackup's own stdio bridge: `"command": "C:\\Program Files\\PromptBackup\\jre\\bin\\java.exe", "args": ["-jar", "C:\\Program Files\\PromptBackup\\prompt-store.war", "mcp-stdio", "--server", "http://localhost:18080"]`. Quit and reopen Claude Desktop afterwards | The server's own instructions ask for the backups; for more weight, paste them into *Settings → personal preferences* |
| **other stdio-only tools** (OpenAI Codex CLI) | The same bridge command, or `"command": "npx", "args": ["-y", "mcp-remote", "http://localhost:18080/mcp"]` (needs Node.js) | the tool's custom instructions or `AGENTS.md` |

`mcpServers` variant (Claude Code, Cursor, Copilot CLI; VS Code reads it too):

```json
{ "mcpServers": { "prompt-backup": { "type": "http", "url": "http://localhost:18080/mcp" } } }
```

Most tools offer MCP tools only in **Agent** mode and ask once to start or trust a new server.

## Tools

| Tool | Purpose |
|------|---------|
| `backup_prompt` | `workspace`, `prompt`, `response` (verbatim), optional `workspacePath`, `model`, `tags`, `conversationId`, `source` — deduplicated per workspace |
| `list_workspaces` | workspaces with prompt and note counts |
| `list_notebooks` | notebooks with note counts, optionally of one `workspace` (unknown workspace → none) |
| `save_note` | `workspace`, `content`, optional `title`, `notebook` (default `General`), `sourcePrompt`, `model`, `tags` |
| `promote_prompt_to_note` | turn a backed-up answer (`id`) into a note; optional `notebook`, `title`, `tags`, `includePrompt` |
| `search_prompts` / `get_prompt` | `query`, optional `workspace`, `mode`, `scope`, `limit` (≤ 200), `starred` (only starred answers) / full exchange by `id` |
| `star_prompt` | star a backed-up answer (`id`) so it waits in the Starred view; `starred: false` removes the star |
| `set_reminder` | the day to come back to a backed-up answer (`id`): `on` (yyyy-MM-dd) or `days` from today; from that day on it waits under Reminders; `remove: true` takes it off |
| `suggest_change` | a change to the user's chats for them to approve: `action` `move` (`ids`, `workspace`), `rename` (one id of the conversation, `name`), `delete` (`ids`), `mark` (the chat's id in `ids`, `kind` decision, question or dead_end, its words as `quote`, an optional `note`) or `outdated` (`marks`: the `id` of each mark that no longer holds), `why`; it changes nothing until the user applies it under Suggestions |
| `list_checklists` | the items left on the checklists (`- [ ] step`) in the user's answers, newest first, each with its `position`, `text` and `key`; optional `workspace`, `query`, `state` (`open`, the default, or `all`), `id` (one answer's whole checklist), `limit` (≤ 20 answers; at most 50 items of each, `checklistMore`), `page` (`next`); an item someone ticked has `tickedBy` (the AI tool, or `user`) and `tickedAt` |
| `tick_checklist_item` | ticks an item off (`id`, `position`, `key` from `list_checklists`; `done: false` unticks it); only the tick changes, never the answer; if the answer was edited and the item has other words now, nothing is ticked; the app shows which AI tool ticked it and when |
| `search_notes` / `get_note` | optional `query` (none = newest), `workspace`, `notebook`, `tags`, `limit`, `page` / full note by `id` |

## Check it

Ask the agent "list my prompt-backup workspaces" (`list_workspaces`), then ask anything and open
http://localhost:18080 — the exchange appears under the project's workspace. Say "save that as a note" and it appears
under **My Notes**.
