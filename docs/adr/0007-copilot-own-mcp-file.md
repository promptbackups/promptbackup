# 7. Connecting Copilot through its own MCP file

Date: 2026-12-23. Story: PBACKUP-44. Status: accepted (the owner approved keeping both entries).

## Context

The setup connected Copilot in VS Code only through VS Code's `%APPDATA%\Code\User\mcp.json`. VS Code's
[MCP reference](https://code.visualstudio.com/docs/agents/reference/mcp-configuration) says that file belongs to the
Local harness, which is removed in February 2027, and that new setups should use Copilot's file:
`$COPILOT_HOME/mcp-config.json`, else `~/.copilot/mcp-config.json`, with `mcpServers` (not `servers`). The Copilot CLI
reads the same file
([configuration folder](https://docs.github.com/en/copilot/reference/copilot-cli-reference/cli-config-dir-reference)).
VS Code can forward `mcp.json` entries to the new Copilot, but nothing says that lasts.

## Options

1. **Keep `mcp.json` only** and rely on forwarding. No change, but saving may stop without a word.
2. **Move to Copilot's file** and remove our old entry. One entry, but VS Code before it reads Copilot's file stops
   saving.
3. **Write both** (chosen). Older VS Code keeps saving; the new Copilot has its own file.

## Decision

Option 3, whenever VS Code is installed. The entry is
`"prompt-backup": {"type": "http", "url": "http://localhost:<port>/mcp", "tools": ["*"]}`. The rules are those of the
other settings files, and stricter because this one can hold keys:

- Only our entry is touched. One that reaches another computer is left, also by an uninstall; the result names that
  computer and nothing else of the address.
- The file is replaced, never written into: the new text goes into a file beside it, which is then moved over it, so a
  full disk can't leave it half written.
- An entry that was there keeps its `tools` and `headers`.
- A file that can't be read, has comments or is not the shape expected is left as it is, and the result says what to
  add. No text of the file goes into the setup's log.
- It is recorded on its own (`COPILOT_MCP`), so an uninstall takes it only when the setup added it.
- `COPILOT_HOME` is followed when it is a full path. The instructions then go into that folder and into `~/.copilot`,
  where VS Code looks. A sandbox run (`--home`) ignores it.

A Copilot CLI without VS Code is not connected: the story covers VS Code.

## Consequences

- VS Code 1.142 and later read both files. With the same name in both, its Local harness uses the `mcp.json` entry and
  disables the other one by default ([microsoft/vscode#340181](https://github.com/microsoft/vscode/pull/340181)).
  Whether **MCP: List Servers** then shows `prompt-backup` once still has to be seen in a signed-in VS Code. If it shows
  it twice, drop the `mcp.json` entry.
- Two calls with the same exchange are saved once: backups are deduplicated.
- Once VS Code removes the Local harness, the `mcp.json` entry can go.
