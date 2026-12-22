# GitHub Copilot Chat (VS Code) → Prompt Backup

| File | What it does | Where it goes |
|------|--------------|---------------|
| `.vscode/mcp.json` | Registers the `prompt-backup` MCP server (`http://localhost:18080/mcp`) | workspace `.vscode/mcp.json` |
| `.github/copilot-instructions.md` | Instruction: call `backup_prompt` with the verbatim prompt + response and the source `copilot-mcp` after every answer | workspace `.github/copilot-instructions.md` (append) |

## One workspace

```bash
mkdir -p /path/to/workspace/.vscode /path/to/workspace/.github
cp integrations/copilot/.vscode/mcp.json /path/to/workspace/.vscode/mcp.json
cat integrations/copilot/.github/copilot-instructions.md >> /path/to/workspace/.github/copilot-instructions.md
```

## All workspaces (user level)

1. Command Palette → **MCP: Open User Configuration** → add the `prompt-backup` entry from `.vscode/mcp.json`.
2. Command Palette → **Chat: New Instructions File** → **User** → paste `copilot-instructions.md` with front matter
   `applyTo: '**'`.

## Check it

1. Start the app: `mvn spring-boot:run` (in `prompt-store`).
2. Command Palette → **MCP: List Servers** → `prompt-backup` → **Start**; Copilot Chat must be in **Agent** mode.
3. The first `backup_prompt` call asks for confirmation — choose **Always allow** so later backups are silent.
4. Ask anything; the exchange appears at <http://localhost:18080> with source `copilot-mcp` (backups saved before the
   instructions asked for it have the source `mcp`; **Import from VS Code** counts both as Copilot's).

Streamable HTTP (`"type": "http"`, `/mcp`) is the transport to use: it is stateless, so the connection survives app
restarts. SSE (`{"type": "sse", "url": "http://localhost:18080/sse"}`) is still served, only for clients without
streamable HTTP; both serve the same tools.
