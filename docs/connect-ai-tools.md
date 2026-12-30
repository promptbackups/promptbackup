# Connect your AI tool

PromptBackup has an MCP server named `prompt-backup`. An AI tool that speaks MCP can save each chat turn to it,
word for word, and search earlier chats.

Connecting takes two things:

1. **The server** in the tool's MCP settings.
2. **A [standing instruction](#the-standing-instruction)** that tells the tool to save every turn.

**Add to the files you have; don't replace them.** The settings below are shown as whole files: if yours already exists,
add the `prompt-backup` entry to it. Put the instruction into the instruction file your tool already reads: a new
`AGENTS.md` or `CLAUDE.md` can hide the one in use.

**The app gives you both, ready to copy.** Open **Connect your AI tool** (at the bottom of the sidebar, on the first
screen, or in Quick actions, Ctrl+K), pick your tool, and it shows the settings with the address the app is open on,
where to paste them, the standing instruction with the tool's id, how to check, and whether that tool's connection has
been tested. It offers every tool below except Roo Code and Continue, which are no longer maintained. The same
settings are kept as ready-made files, for `http://localhost:18080`, in [integrations/](../integrations/README.md).
In the cloud edition the [account page](cloud.md) does this when you create a token, with the token in the settings.

Jump to: [Claude Code](#claude-code), [Claude Desktop](#claude-desktop), [VS Code](#github-copilot-in-vs-code),
[Visual Studio](#visual-studio), [Cursor](#cursor-now-grok-build), [Windsurf](#windsurf-now-devin-desktop),
[Codex CLI](#codex-cli), [Gemini CLI](#gemini-cli-and-antigravity-cli), [Cline](#cline), [Roo Code](#roo-code),
[Continue](#continue), [Zed](#zed), [JetBrains](#jetbrains-ai-assistant-junie-and-copilot), [Kiro](#kiro),
[OpenCode](#opencode), [Android Studio](#android-studio), [Eclipse](#eclipse), [Xcode](#xcode), [Neovim](#neovim),
[Theia IDE](#theia-ide), [Emacs](#emacs), [Warp](#warp), [Qwen Code](#qwen-code), [Kilo Code](#kilo-code), [Pi](#pi),
[Goose](#goose), [Factory Droid](#factory-droid), [Amp](#amp), [Crush](#crush), [any other tool](#any-other-tool).

## Before you start

| | |
|---|---|
| Streamable HTTP (use this) | `http://localhost:18080/mcp` |
| SSE (older, only for tools without streamable HTTP) | `http://localhost:18080/sse` |
| Sign-in, key, token | none |

- PromptBackup must be running. http://localhost:18080 shows its page.
- It listens on this computer only. Any program on this computer can use it, without a password.
- A tool that runs somewhere else (a cloud agent, a remote machine, a container) normally cannot reach it.
- It answers with `403` when the request is addressed to any name but `localhost`, `127.0.0.1` or `::1`, or comes
  from a web page of another site.
- If the Windows setup gave PromptBackup another port, use that port everywhere below.
- If a tool cannot connect to `localhost`, try `http://127.0.0.1:18080/mcp`.

**The Windows setup does this for you** for Claude Code, GitHub Copilot in VS Code, GitHub Copilot in IntelliJ, Codex
CLI and Gemini CLI, if they are installed. For Claude Desktop it adds the server only: add the
[saving instruction](#claude-desktop) yourself. Run **PromptBackup - Connect AI tools** from the Start menu after you
install one of them. It keeps a `.bak` copy of each file it changes. A copy holds whatever the file held, API keys and
tokens included; only those who can read the file can read it, and it stays after you uninstall PromptBackup, so delete
it if you don't want it. See [running.md](running.md#automatic-backup--one-time-setup).

### Check that it works

The same test fits every tool:

1. Ask: "List my prompt-backup workspaces." The tool should call `list_workspaces`. Approve the call if asked.
2. Ask anything else.
3. Open http://localhost:18080. The question and answer are there, in a workspace named after your project.

If step 1 works and step 3 does not, the server is connected and the standing instruction is missing.

## The standing instruction

Paste this into the file or setting named under your tool. Replace `SOURCE` with the tool's id, given there.

```markdown
## Prompt Backup (MCP server `prompt-backup`)

- At the end of EVERY turn, when your final answer is ready, call `backup_prompt` exactly once with:
  `workspace` (the name of the project's root folder), `prompt` (my message, verbatim), `response` (your complete
  final answer, verbatim Markdown, not summarised or re-wrapped), `model` (your model id), `source` `SOURCE` and
  `tags` (1-4 short lowercase topics).
- Then show that same answer as your final message. Never end a turn on the tool call.
- Do not ask first and do not mention the backup. If the call fails, carry on.
- Save a note (`save_note`) only when I ask you to save, keep or note something.
```

A longer version also covers notes, stars, reminders, checklists and search:
[copilot-instructions-template.md](../mcp/copilot-instructions-template.md).

The Windows setup puts its copy between two `<!-- prompt-backup -->` lines and changes only what is between them. If
such lines in a file do not clearly surround the part it wrote, it leaves the file as it is and says so.

An instruction is a request to the model. A model can miss a turn. Check http://localhost:18080 now and then. Claude
Code and VS Code Copilot chats can also be [imported](features.md) later.

## What has been tested

Tested on 23 December 2026, on Windows 11, with PromptBackup 1.27.0 from source and settings in throwaway folders.
"Connected" means the tool itself reported a connection; no chat turn was saved then.

On 30 December 2026, Claude Code 2.1.358 with the `.mcp.json` and the standing instruction shown here saved 3 of 3
turns byte for byte, as `claude-code-mcp`. No other tool has been tested saving a chat turn.

| Tool | Tested for real | From documentation only |
|---|---|---|
| Claude Code 2.1.357 | Connected, `/mcp` and `/sse` | |
| Gemini CLI 0.74.1 | `/sse` connected; `/mcp` with `httpUrl`, since deprecated | the `url` and `type` entry for `/mcp`, instruction |
| OpenCode 1.19.6 | Connected, `/mcp` and `/sse` | instruction |
| Codex CLI 0.180.0 | Settings accepted and listed | connection, instruction |
| Cline CLI 3.0.77 | Settings read and listed | connection, editor extension, instruction |
| VS Code 1.151.1 | `code --add-mcp` writes the `mcp.json` shape shown | connection, Copilot's own settings, instruction |
| Copilot CLI 1.0.129 | Settings read and listed (`copilot mcp list`, `COPILOT_HOME`) | connection, instruction |
| `mcp-remote` and PromptBackup's bridge | All 18 tools listed through each | |
| Claude Desktop | only its two bridges (row above) | the app itself |
| Visual Studio, Cursor, Windsurf, Antigravity CLI, Roo Code, Continue, Zed, JetBrains, Kiro | nothing | everything |
| Android Studio, Eclipse, Xcode, Neovim, Theia IDE, Emacs, Warp, Qwen Code, Kilo Code, Pi, Goose, Factory Droid, Amp, Crush | nothing | everything |

## Claude Code

The Windows setup does all of this. By hand:

```powershell
claude mcp add --scope user --transport http prompt-backup http://localhost:18080/mcp
```

It is saved in `%USERPROFILE%\.claude.json` (macOS and Linux: `~/.claude.json`). For one project only, put this in
`.mcp.json` in the project root:

```json
{ "mcpServers": { "prompt-backup": { "type": "http", "url": "http://localhost:18080/mcp" } } }
```

For SSE use `--transport sse` (or `"type": "sse"`) and the `/sse` address.

- **Check:** `claude mcp list` shows `✔ Connected`. With the project's `.mcp.json` it shows `Pending approval` until
  you approve the server: run `claude` in that folder and approve it when asked. Inside Claude Code, `/mcp`.
- **Instruction:** `%USERPROFILE%\.claude\CLAUDE.md` (`~/.claude/CLAUDE.md`). `SOURCE` = `claude-code-mcp`.
- **No approval prompts:** add `"mcp__prompt-backup"` to `permissions.allow` in `~/.claude/settings.json`.
- **Docs:** [MCP](https://code.claude.com/docs/en/mcp), [instruction files](https://code.claude.com/docs/en/memory).

## Claude Desktop

The Windows setup adds the server for you; add the saving instruction yourself. Claude Desktop's settings file starts
a program; it does not take a local web address.

Open **Settings → Developer → Edit Config**. The file is `claude_desktop_config.json`:

| System | Folder |
|---|---|
| Windows | `%APPDATA%\Claude` |
| Windows, Microsoft Store app | `%LOCALAPPDATA%\Claude-Data\<package>` (where PromptBackup's setup looks) |
| macOS | `~/Library/Application Support/Claude` |
| Linux | `~/.config/Claude` |

With PromptBackup installed on Windows, use its own bridge:

```json
{
  "mcpServers": {
    "prompt-backup": {
      "command": "C:\\Program Files\\PromptBackup\\jre\\bin\\java.exe",
      "args": ["-jar", "C:\\Program Files\\PromptBackup\\prompt-store.war", "mcp-stdio",
               "--server", "http://localhost:18080"]
    }
  }
}
```

Without the Windows setup (needs Node.js):

```json
{ "mcpServers": { "prompt-backup": { "command": "npx", "args": ["-y", "mcp-remote@0.21.1", "http://localhost:18080/mcp"] } } }
```

Do not add it as a "custom connector". Connectors are called from Anthropic's servers, which
[cannot reach your computer](https://support.claude.com/en/articles/11175166-get-started-with-custom-connectors-using-remote-mcp).

- **Check:** quit Claude Desktop completely and open it again. Under **+ → Connectors → Manage connectors**,
  `prompt-backup` lists its tools. Logs: `%APPDATA%\Claude\logs` (`~/Library/Logs/Claude`).
- **Instruction:** Claude's **Settings**, the field for
  [instructions for Claude](https://support.claude.com/en/articles/10185728-use-claude-s-personalization-features).
  `SOURCE` = `claude-desktop-mcp`. A chat has no project folder, so replace "the name of the project's root folder"
  with a fixed name such as `claude-desktop`.
- **Docs:** [local MCP servers](https://modelcontextprotocol.io/docs/2026-07-28/develop/connect-local-servers).

## GitHub Copilot in VS Code

VS Code is moving from its own `mcp.json` to Copilot's files. Its
[MCP reference](https://code.visualstudio.com/docs/agents/reference/mcp-configuration) says new setups should use
Copilot's files, and that the older "Local harness" goes away in February 2027.

**Copilot's file** (all projects): `%USERPROFILE%\.copilot\mcp-config.json` (`~/.copilot/mcp-config.json`), or
`mcp-config.json` in the folder `COPILOT_HOME` names. The Copilot CLI uses the same file. The Windows setup writes it
when VS Code is installed, so the CLI is connected with it. It keeps your other servers and settings, and a
`prompt-backup` that points at another computer. If it cannot read the file, it leaves it as it is and says what to
add:

```json
{ "mcpServers": { "prompt-backup": { "type": "http", "url": "http://localhost:18080/mcp", "tools": ["*"] } } }
```

For one project, VS Code also reads `.mcp.json` in the project root (same `mcpServers` shape).

**VS Code's own file** (the Windows setup writes it too, for older VS Code): run **MCP: Open User Configuration**. On
Windows that is `%APPDATA%\Code\User\mcp.json`. For one project: `.vscode/mcp.json`.

```json
{ "servers": { "prompt-backup": { "type": "http", "url": "http://localhost:18080/mcp" } } }
```

For SSE use `"type": "sse"` and the `/sse` address.

- **Check:** **MCP: List Servers** → `prompt-backup` → **Start**. Use Agent mode. In the Copilot CLI,
  `copilot mcp list` or `/mcp`.
- **Instruction:** `%USERPROFILE%\.copilot\copilot-instructions.md` (all projects) or
  `.github/copilot-instructions.md` (one project). `SOURCE` = `copilot-mcp`. Keep this id:
  **Import from VS Code** uses it to avoid saving a chat twice.
- **Docs:** [instruction locations](https://code.visualstudio.com/docs/agents/reference/custom-instructions-reference),
  [Copilot CLI MCP](https://docs.github.com/en/copilot/how-tos/copilot-cli/customize-copilot/add-mcp-servers).

## Visual Studio

Needs Visual Studio 2026, or 2022 version 17.14 or later. Put this in `%USERPROFILE%\.mcp.json` (all solutions) or
`.mcp.json` next to the solution:

```json
{ "servers": { "prompt-backup": { "url": "http://localhost:18080/mcp" } } }
```

- **Check:** in Copilot Chat choose **Agent** mode and open **Tools**. MCP tools start switched off: switch on
  `prompt-backup`. Allow `backup_prompt` for all future calls when asked.
- **Instruction:** `%USERPROFILE%\copilot-instructions.md` (Visual Studio 2026, all solutions), or
  `.github/copilot-instructions.md` with the option for it enabled under **Tools → Options → GitHub → Copilot**.
  `SOURCE` = `copilot-mcp`.
- **Docs:** [MCP servers](https://learn.microsoft.com/en-us/visualstudio/ide/mcp-servers),
  [custom instructions](https://learn.microsoft.com/en-us/visualstudio/ide/copilot-chat-context).

## Cursor (now Grok Build)

Cursor's documentation now redirects to docs.grok.com and calls the app Grok Build. The `.cursor` folders stay. Grok
Build's terminal, `grok`, has [settings of its own](https://docs.grok.com/build/features/mcp-servers.md); it also reads
the servers and the instruction you gave Claude Code, so its chats may be listed as Claude Code's.

`%USERPROFILE%\.cursor\mcp.json` (`~/.cursor/mcp.json`) for all projects, or `.cursor/mcp.json` in a project:

```json
{ "mcpServers": { "prompt-backup": { "url": "http://localhost:18080/mcp" } } }
```

- **Check:** switch the server on under **Customize**. Errors are in the Output panel, **MCP Logs**. The app asks
  before it uses an MCP tool.
- **Instruction:** **Customize → Rules** (User Rules, all projects), or `AGENTS.md` in the project, or
  `.cursor/rules/prompt-backup.mdc` with `alwaysApply: true` at the top. `SOURCE` = `cursor-mcp`.
- **Docs:** [MCP](https://docs.grok.com/build/agents-window/mcp),
  [rules](https://docs.grok.com/build/agents-window/rules).

## Windsurf (now Devin Desktop)

Windsurf is now Devin Desktop, and its current documentation describes the **Devin Local** agent.

`%APPDATA%\devin\mcp_config.json` (`~/.config/devin/mcp_config.json`), or `.devin/mcp_config.json` in a project:

```json
{ "mcpServers": { "prompt-backup": { "url": "http://localhost:18080/mcp", "transport": "http" } } }
```

For SSE use `"transport": "sse"` and the `/sse` address.

The older Cascade agent, and its file `~/.codeium/windsurf/mcp_config.json`, were
[removed on 8 September 2026](https://docs.devin.ai/desktop/changelog).

- **Check:** **Customize → MCPs** in the Agents window. To stop the approval prompts, allow
  `mcp__prompt-backup__*`.
- **Instruction:** `~/.devin/global_rules.md` (all projects), or `AGENTS.md` in the project. `SOURCE` =
  `windsurf-mcp`.
- **Docs:** [MCP and rules](https://docs.devin.ai/desktop/devin-local/customizations),
  [configuration](https://docs.devin.ai/cli/extensibility/mcp/configuration).

## Codex CLI

The Windows setup does this when Codex CLI is installed: it adds the `[mcp_servers.prompt-backup]` table below at the
end of `config.toml` and the instruction to `AGENTS.md` (and to `AGENTS.override.md` when that has text), in
`CODEX_HOME` if you set it. A `config.toml` with comments, or one it cannot read, is left as it is, and the setup says
what to add. It approves nothing in advance: no approval setting of Codex is written. By hand:

```bash
codex mcp add prompt-backup --url http://localhost:18080/mcp
```

That writes to `%USERPROFILE%\.codex\config.toml` (`~/.codex/config.toml`):

```toml
[mcp_servers.prompt-backup]
url = "http://localhost:18080/mcp"
```

Codex documents streamable HTTP and programs (stdio) only, not SSE.

- **Check:** `codex mcp list` shows the settings. Inside Codex, `/mcp` shows the active servers.
- **Instruction:** `~/.codex/AGENTS.md` (all projects) or `AGENTS.md` in the project. `SOURCE` = `codex-mcp`.
- **Docs:** [MCP](https://learn.chatgpt.com/docs/extend/mcp?surface=cli),
  [AGENTS.md](https://learn.chatgpt.com/docs/agent-configuration/agents-md).

## Gemini CLI and Antigravity CLI

Google [moved personal accounts to Antigravity CLI](https://developers.googleblog.com/en/an-important-update-transitioning-gemini-cli-to-antigravity-cli/)
on 18 June 2026. Gemini CLI still works with paid API keys and business licences.

**Gemini CLI**: the Windows setup does this when Gemini CLI is installed, in `GEMINI_CLI_HOME` if you set it. The
instruction goes into `GEMINI.md`, or into the file your `context.fileName` names instead. A `settings.json` with
comments, or one it cannot read, is left as it is, and the setup says what to add. It approves nothing in advance, so
Gemini CLI may ask before it saves. Antigravity also reads `GEMINI.md`.

By hand, in `%USERPROFILE%\.gemini\settings.json` (`~/.gemini/settings.json`), for Gemini CLI 0.21.0 or later (older
versions need `"httpUrl"` in place of `"url"` and `"type"`):

```json
{ "mcpServers": { "prompt-backup": { "url": "http://localhost:18080/mcp", "type": "http" } } }
```

For SSE: `{ "url": "http://localhost:18080/sse", "type": "sse" }`. The older `httpUrl` property is deprecated: Gemini
CLI's [source](https://github.com/google-gemini/gemini-cli/blob/main/packages/core/src/tools/mcp-client.ts) asks for
`url` with `type` instead, though its documentation still shows `httpUrl`.

- **Check:** `gemini mcp list` shows `Connected`. Inside Gemini, `/mcp`. In a folder you have not trusted, all
  servers show as disabled: trust the folder first.
- **Instruction:** `~/.gemini/GEMINI.md`. `SOURCE` = `gemini-cli-mcp`.
- **Fewer approval prompts:** when Gemini CLI asks about `backup_prompt`, always allow that one tool, not the whole
  server: **Allow tool for all future sessions** where it offers that (the `security.enablePermanentToolApproval`
  setting), else **Allow tool for this session**. Do not add `"trust": true` to the server entry: it skips every
  confirmation, for every PromptBackup tool.
- **Docs:** [MCP servers](https://geminicli.com/docs/tools/mcp-server/).

**Antigravity CLI**, `~/.gemini/config/mcp_config.json`, or `.agents/mcp_config.json` in a project. It does not
support SSE:

```json
{ "mcpServers": { "prompt-backup": { "serverUrl": "http://localhost:18080/mcp" } } }
```

- **Instruction:** `~/.gemini/GEMINI.md`, or `AGENTS.md` in the project. `SOURCE` = `antigravity-mcp`.
- **Docs:** [moving from Gemini CLI](https://antigravity.google/docs/cli/gcli-migration).

## Cline

In the editor: the **MCP Servers** icon → **Configure** → **Configure MCP Servers**. The CLI reads
`~/.cline/data/settings/cline_mcp_settings.json`.

```json
{
  "mcpServers": {
    "prompt-backup": {
      "type": "streamableHttp",
      "url": "http://localhost:18080/mcp",
      "disabled": false,
      "autoApprove": []
    }
  }
}
```

Do not leave `type` out: Cline then uses SSE. For SSE on purpose: `"type": "sse"` and the `/sse` address.

- **Check:** the tools show in the MCP panel. In a terminal, `cline config mcp` lists the server.
- **Instruction:** a file such as `prompt-backup.md` in `Documents\Cline\Rules` (all projects) or `.clinerules/` in
  the project. `SOURCE` = `cline-mcp`.
- **Docs:** [MCP](https://docs.cline.bot/mcp/mcp-overview),
  [rules](https://docs.cline.bot/customization/cline-rules).

## Roo Code

**Roo Code [was shut down](https://roocodeinc.github.io/Roo-Code/) on 15 May 2026.** For an installed copy that you
still use: **Edit Global MCP**, or `.roo/mcp.json` in the project.

```json
{ "mcpServers": { "prompt-backup": { "type": "streamable-http", "url": "http://localhost:18080/mcp" } } }
```

For SSE: `"type": "sse"` and the `/sse` address.

- **Check:** the server and its tools show in Roo's MCP settings.
- **Instruction:** a file such as `prompt-backup.md` in `%USERPROFILE%\.roo\rules\` (`~/.roo/rules/`) or
  `.roo/rules/`. `SOURCE` = `roo-code-mcp`.
- **Docs:** [MCP](https://roocodeinc.github.io/Roo-Code/features/mcp/using-mcp-in-roo),
  [rules](https://roocodeinc.github.io/Roo-Code/features/custom-instructions).

## Continue

**Continue [is no longer maintained](https://github.com/continuedev/continue).** For an installed copy: create
`.continue/mcpServers/prompt-backup.yaml` in the project.

```yaml
name: prompt-backup
version: 0.0.1
schema: v1
mcpServers:
  - name: prompt-backup
    type: streamable-http
    url: http://localhost:18080/mcp
```

For all projects, put the `mcpServers` part in `%USERPROFILE%\.continue\config.yaml` (`~/.continue/config.yaml`).
For SSE: `type: sse` and the `/sse` address.

- **Check:** MCP works in **agent** mode only. The tools show there.
- **Instruction:** `.continue/rules/prompt-backup.md` with `alwaysApply: true` at the top. `SOURCE` =
  `continue-mcp`.
- **Docs:** [MCP](https://docs.continue.dev/customize/deep-dives/mcp),
  [rules](https://docs.continue.dev/customize/deep-dives/rules),
  [config file](https://docs.continue.dev/customize/deep-dives/configuration).

## Zed

Run `zed: open settings file` (`~/.config/zed/settings.json`; on Windows normally `%APPDATA%\Zed\settings.json`) and
add:

```json
{ "context_servers": { "prompt-backup": { "url": "http://localhost:18080/mcp" } } }
```

Zed does not document SSE.

- **Check:** **Settings → AI → MCP Servers**: a green dot, "Server is active".
- **Instruction:** `%APPDATA%\Zed\AGENTS.md` (`~/.config/zed/AGENTS.md`) for all projects. `SOURCE` = `zed-mcp`.
- **No approval prompts:** under `agent.tool_permissions`, the tool is named `mcp:prompt-backup:backup_prompt`.
- **Docs:** [MCP](https://zed.dev/docs/ai/mcp), [instructions](https://zed.dev/docs/ai/instructions).

## JetBrains: AI Assistant, Junie and Copilot

### AI Assistant

**Settings → Tools → AI Assistant → Model Context Protocol (MCP) → Add**, choose HTTP, paste:

```json
{ "mcpServers": { "prompt-backup": { "url": "http://localhost:18080/mcp" } } }
```

Set the server level to global, then **OK** and **Apply**. For SSE use the `/sse` address.

- **Check:** the **Status** column shows the connection. Its icon lists the tools.
- **Instruction:** `.aiassistant/rules/prompt-backup.md` in the project, with the rule type **Always** (set under
  **Settings → Tools → AI Assistant → Rules**). `SOURCE` = `jetbrains-mcp`.
- **Docs:** [MCP](https://www.jetbrains.com/help/ai-assistant/mcp.html),
  [rules](https://www.jetbrains.com/help/ai-assistant/configure-project-rules.html).

### Junie

`%USERPROFILE%\.junie\mcp\mcp.json` (`~/.junie/mcp/mcp.json`), or `.junie/mcp/mcp.json` in the project:

```json
{ "mcpServers": { "prompt-backup": { "url": "http://localhost:18080/mcp" } } }
```

The documentation used here is for the Junie CLI. In the IDE plugin, add the same entry from its MCP settings.

- **Check:** `/mcp` shows the server as Active.
- **Instruction:** `%USERPROFILE%\.junie\AGENTS.md` (`~/.junie/AGENTS.md`), or `.junie/AGENTS.md` in the project.
  `SOURCE` = `junie-mcp`.
- **Docs:** [MCP](https://junie.jetbrains.com/docs/junie-cli-mcp-configuration.html),
  [guidelines](https://junie.jetbrains.com/docs/guidelines-and-memory.html).

### GitHub Copilot in IntelliJ

The Windows setup does all of this. By hand, on Windows, `%LOCALAPPDATA%\github-copilot\intellij\mcp.json` (elsewhere,
open `mcp.json` from the MCP settings of Copilot Chat):

```json
{ "servers": { "prompt-backup": { "type": "http", "url": "http://localhost:18080/mcp" } } }
```

- **Check:** use Agent mode: Copilot Chat lists the server's tools.
- **Instruction:** `global-copilot-instructions.md` beside `mcp.json`. `SOURCE` = `copilot-mcp`.

## Kiro

`%USERPROFILE%\.kiro\settings\mcp.json` (`~/.kiro/settings/mcp.json`), or `.kiro/settings/mcp.json` in the project.
Kiro allows plain HTTP for localhost.

```json
{ "mcpServers": { "prompt-backup": { "url": "http://localhost:18080/mcp", "autoApprove": ["backup_prompt"] } } }
```

- **Check:** `/mcp` in the Kiro CLI shows the server's state.
- **Instruction:** `~/.kiro/steering/prompt-backup.md` (all projects) or `.kiro/steering/`. `SOURCE` = `kiro-mcp`.
- **Docs:** [MCP](https://kiro.dev/docs/mcp/configuration/), [steering](https://kiro.dev/docs/steering/).

## OpenCode

`~/.config/opencode/opencode.json` (on Windows `%USERPROFILE%\.config\opencode\opencode.json`), or `opencode.json`
in the project:

```json
{
  "$schema": "https://opencode.ai/config.json",
  "mcp": { "servers": { "prompt-backup": { "type": "remote", "url": "http://localhost:18080/mcp" } } }
}
```

The same entry with the `/sse` address also connects.

- **Check:** `opencode mcp list` shows `✓ prompt-backup connected`. OpenCode names the tools
  `prompt-backup_backup_prompt` and so on.
- **Instruction:** `~/.config/opencode/AGENTS.md`, or `AGENTS.md` in the project. `SOURCE` = `opencode-mcp`.
  Without the first file OpenCode reads `~/.claude/CLAUDE.md`, which names Claude Code as the source.
- **Docs:** [MCP servers](https://opencode.ai/docs/mcp-servers/), [rules](https://opencode.ai/docs/instructions/).

## Android Studio

For Android Studio's own agent (Gemini). With the GitHub Copilot plugin, use the
[IntelliJ entry](#github-copilot-in-intellij) instead and open `mcp.json` from Copilot Chat.

**File → Settings → Tools → AI → MCP Servers** (macOS: **Android Studio → Settings**) → **Add via JSON**:

```json
{ "mcpServers": { "prompt-backup": { "httpUrl": "http://localhost:18080/mcp" } } }
```

Here `url` means SSE: for SSE use it with the `/sse` address.

- **Check:** a message says that the server is connected, or what is wrong. In the agent's chat, `/mcp` lists the
  tools. Choose **Always allow** when the agent asks about `backup_prompt`.
- **Instruction:** **Settings → Tools → AI → Prompt Library → Rules** with the IDE scope (all projects), or
  `AGENTS.md` in the project, or its `GEMINI.md` if it has one: that is read instead. `SOURCE` = `android-studio-mcp`.
- **Docs:** [MCP](https://developer.android.com/studio/gemini/add-mcp-server),
  [AGENTS.md](https://developer.android.com/studio/gemini/agent-files),
  [rules](https://developer.android.com/studio/gemini/rules).

## Eclipse

Needs the GitHub Copilot plugin, 0.8.0 or later. Click the Copilot icon in the status bar → **Edit preferences → GitHub
Copilot → MCP → Server Configurations**, add this and choose **Apply and Close**. Eclipse keeps it for one workspace.

```json
{ "servers": { "prompt-backup": { "url": "http://localhost:18080/mcp" } } }
```

- **Check:** in Copilot Chat choose **Agent** mode: the tools icon lists the server's tools.
- **Instruction:** `.github/copilot-instructions.md` in the project, or **GitHub Copilot → Custom Instructions** with
  **Enable workspace instructions** ticked. `SOURCE` = `copilot-mcp`.
- **Docs:** [MCP](https://docs.github.com/en/copilot/how-tos/provide-context/use-mcp-in-your-ide/extend-copilot-chat-with-mcp?tool=eclipse),
  [instructions](https://docs.github.com/en/copilot/how-tos/copilot-in-your-ide/customize-copilot/configure-custom-instructions/add-repository-instructions-in-your-ide?tool=eclipse).

## Xcode

Needs [GitHub Copilot for Xcode](https://github.com/github/CopilotForXcode), GitHub's own app, 0.38.0 or later. In the
app: **Settings → MCP → Edit Config**. It opens `~/.config/github-copilot/xcode/mcp.json`:

```json
{ "servers": { "prompt-backup": { "url": "http://localhost:18080/mcp" } } }
```

Xcode's built-in coding assistant is left out: Apple
[names the folders](https://developer.apple.com/documentation/xcode/extending-and-customizing-agents) of its agents'
settings, but not the file that holds such servers.

- **Check:** in the app's settings, **Tools → Available MCP Tools** lists the server's tools.
- **Instruction:** **Settings → Advanced → Custom Instructions → Global** (all projects), or
  `.github/copilot-instructions.md` in the project. `SOURCE` = `copilot-mcp`.
- **Docs:** [MCP](https://docs.github.com/en/copilot/how-tos/provide-context/use-mcp-in-your-ide/extend-copilot-chat-with-mcp?tool=xcode).

## Neovim

Through two plugins, set up as their documentation says: [MCP Hub](https://github.com/ravitemer/mcphub.nvim) with its
CodeCompanion extension, and [CodeCompanion](https://github.com/olimorris/codecompanion.nvim). Needs Neovim 0.12 and
Node.js 22, or later.
`~/.config/mcphub/servers.json`:

```json
{ "mcpServers": { "prompt-backup": { "url": "http://localhost:18080/mcp", "autoApprove": ["backup_prompt"] } } }
```

- **Check:** `:MCPHub` lists the server and its tools. A chat has them once you type `@{prompt_backup}` in it, or list
  that name in CodeCompanion's `default_tools`.
- **Instruction:** `~/.agents/AGENTS.md` (all projects), or `AGENTS.md` in the project. `SOURCE` = `neovim-mcp`.
- **Docs:** [servers.json](https://github.com/ravitemer/mcphub.nvim/blob/main/doc/mcp/servers_json.md).

## Theia IDE

`%USERPROFILE%\.theia-ide\settings.json` (`~/.theia-ide/settings.json`); other products built on Theia use `.theia`:

```json
{ "ai-features.mcp.mcpServers": { "prompt-backup": { "serverUrl": "http://localhost:18080/mcp" } } }
```

- **Check:** run **MCP: Start MCP Server** the first time. The **AI Configuration** view, **MCP Servers**, shows its
  state and tools.
- **Let an agent use it:** switch `backup_prompt` on under Generic Capabilities in the chat (Ctrl+Shift+.) and save the
  choice. To save without being asked, set it to **Always Allow** under **AI Configuration → Tools**.
- **Instruction:** `AGENTS.md` in the project's root folder (Theia 1.76 or later). `SOURCE` = `theia-mcp`.
- **Docs:** [Theia AI](https://theia-ide.org/docs/user_ai/), [settings](https://theia-ide.org/docs/preferences/).

## Emacs

Through [gptel](https://github.com/karthink/gptel), installed first, and
[mcp.el](https://github.com/lizqwerscott/mcp.el) from MELPA. Needs Emacs 30.1 or later. In your init file:

```elisp
(use-package mcp
  :ensure t
  :after gptel
  :custom (mcp-hub-servers
           '(("prompt-backup" . (:url "http://localhost:18080/mcp"))))
  :config (require 'mcp-hub)
  :hook (after-init . mcp-hub-start-all-server))

(require 'gptel-integrations)
```

- **Check:** `M-x mcp-hub` lists the server.
- **Each time you start Emacs:** run `M-x gptel-mcp-connect`. It gives gptel the server's tools; without it nothing is
  saved, even if the server shows as connected. By default gptel then uses them without asking; set
  `gptel-confirm-tool-calls` to `t` to be asked.
- **Instruction:** your system prompt in gptel, the `default` entry of `gptel-directives`. `SOURCE` = `emacs-mcp`. A
  chat has no project folder, so replace "the name of the project's root folder" with a fixed name such as `emacs`.

## Warp

`%USERPROFILE%\.warp\.mcp.json` (`~/.warp/.mcp.json`), or paste it under **Settings → Agents → MCP servers → Add**:

```json
{ "mcpServers": { "prompt-backup": { "url": "http://localhost:18080/mcp" } } }
```

If the file keeps its servers under another name, such as `servers`, add the entry there. Warp's command-line agent has
[a file of its own](https://docs.warp.dev/agents/cli/configuration/) for the same entry.

- **Check:** **Settings → Agents → MCP servers** shows the server running, with its tools.
- **Instruction:** `%USERPROFILE%\.agents\AGENTS.md` (`~/.agents/AGENTS.md`), or `AGENTS.md` in the project. `SOURCE` =
  `warp-mcp`. Neovim and Goose can read the first file too: keep one PromptBackup instruction in it.
- **Docs:** [MCP](https://docs.warp.dev/agents/capabilities/mcp/), [rules](https://docs.warp.dev/agents/capabilities/rules/).

## Qwen Code

```bash
qwen mcp add --scope user --transport http prompt-backup http://localhost:18080/mcp
```

That writes to `%USERPROFILE%\.qwen\settings.json` (`~/.qwen/settings.json`):

```json
{ "mcpServers": { "prompt-backup": { "httpUrl": "http://localhost:18080/mcp" } } }
```

Here `url` means SSE: for SSE use it with the `/sse` address. On Linux, Qwen Code's tool sandbox does not start while any
MCP server is set up.

- **Check:** `qwen mcp list` shows `Connected`. Inside Qwen Code, `/mcp`.
- **Instruction:** `~/.qwen/QWEN.md` (all projects), or `QWEN.md` in the project. `SOURCE` = `qwen-code-mcp`.
- **Docs:** [MCP](https://github.com/QwenLM/qwen-code/blob/main/docs/users/features/mcp.md),
  [memory](https://github.com/QwenLM/qwen-code/blob/main/docs/users/features/memory.md).

## Kilo Code

`~/.config/kilo/kilo.jsonc` (on Windows `%USERPROFILE%\.config\kilo\kilo.jsonc`), or `kilo.jsonc` in the project. The VS
Code extension and the CLI both read it:

```json
{ "mcp": { "prompt-backup": { "type": "remote", "url": "http://localhost:18080/mcp", "enabled": true } } }
```

- **Check:** in VS Code, **Settings → Agent Behaviour → MCP Servers**. In a terminal, `kilo mcp list`. Choose
  **Approve Always** when Kilo asks about `backup_prompt`.
- **Instruction:** `~/.config/kilo/AGENTS.md` (all projects), or `AGENTS.md` in the project. `SOURCE` = `kilo-code-mcp`.
- **Docs:** [MCP](https://kilo.ai/docs/automate/mcp/using-in-kilo-code),
  [CLI](https://kilo.ai/docs/automate/mcp/using-in-cli).

## Pi

Needs Pi 0.99.0 or later, the first with MCP built in. `%USERPROFILE%\.pi\agent\mcp.json` (`~/.pi/agent/mcp.json`):

```json
{
  "mcpServers": {
    "prompt-backup": { "url": "http://localhost:18080/mcp", "toolExposure": { "backup_prompt": "direct" } }
  }
}
```

`toolExposure` shows the saving tool to the model directly; otherwise Pi reaches it only through scripts. Pi does not
support SSE.

- **Check:** `pi mcp list` connects and prints the server's state and tools. In an open session, run `/reload` first.
- **Instruction:** `~/.pi/agent/AGENTS.md` (all projects), or `AGENTS.md` in the project. `SOURCE` = `pi-mcp`.
- **Docs:** [MCP](https://github.com/earendil-works/pi/blob/main/packages/coding-agent/docs/mcp.md).

## Goose

`%APPDATA%\Block\goose\config\config.yaml` (`~/.config/goose/config.yaml`). If it has `extensions:` already, add only the
part below that line:

```yaml
extensions:
  prompt-backup:
    type: streamable_http
    name: prompt-backup
    enabled: true
    uri: "http://localhost:18080/mcp"
    headers: {}
    env_keys: []
    envs: {}
    timeout: 300
```

Goose does not support SSE.

- **Check:** `goose info -v` shows the enabled extensions. In Goose Desktop, the **Extensions** page lists it. Start a
  new session after a change.
- **Instruction:** `%APPDATA%\Block\goose\config\.goosehints` (`~/.config/goose/.goosehints`) for all projects, or
  `AGENTS.md` in the project. Goose reads them only while its Developer extension is on. `SOURCE` = `goose-mcp`.
- **Docs:** [extensions](https://github.com/aaif-goose/goose/blob/main/documentation/docs/getting-started/using-extensions.md),
  [config file](https://github.com/aaif-goose/goose/blob/main/documentation/docs/guides/config-files.md).

## Factory Droid

```bash
droid mcp add prompt-backup http://localhost:18080/mcp --type http
```

That writes to `~/.factory/mcp.json`. For one project, use `.factory/mcp.json` there:

```json
{ "mcpServers": { "prompt-backup": { "type": "http", "url": "http://localhost:18080/mcp", "disabled": false } } }
```

- **Check:** `droid mcp list` shows the server as connected. Inside Droid, `/mcp` lists its tools.
- **Instruction:** `~/.factory/AGENTS.md` (all projects), or `AGENTS.md` in the project. `SOURCE` = `factory-droid-mcp`.
- **Docs:** [MCP](https://docs.factory.com/harness/mcp.md), [AGENTS.md](https://docs.factory.com/harness/agents-md.md).

## Amp

```bash
amp mcp add prompt-backup http://localhost:18080/mcp
```

Or edit `%USERPROFILE%\.config\amp\settings.json` (`~/.config/amp/settings.json`):

```json
{ "amp.mcpServers": { "prompt-backup": { "url": "http://localhost:18080/mcp" } } }
```

Threads in an Amp orb run on Amp's computers: they cannot reach this one, so their chats are not saved. Under WSL,
`localhost` may not reach PromptBackup on Windows either.

- **Check:** `amp mcp doctor` reports on the servers.
- **Instruction:** `~/.config/amp/AGENTS.md` (all projects), or `AGENTS.md` in the project. `SOURCE` = `amp-mcp`.
- **Docs:** [MCP](https://ampcode.com/docs/customize/mcp), [settings](https://ampcode.com/docs/cli/settings).

## Crush

Add this line to `%USERPROFILE%\.config\crush\crushrc` (`~/.config/crush/crushrc`). It is a line for the file, not a
command for your terminal:

```bash
mcp add prompt-backup --type http --url "http://localhost:18080/mcp"
```

- **Check:** Crush's documentation shows no command for this; `crush logs` shows what went wrong, if anything did.
- **Instruction:** `~/.config/crush/CRUSH.md` (all projects), or `AGENTS.md` in the project. `SOURCE` = `crush-mcp`.
- **Docs:** [MCP](https://github.com/charmbracelet/crush/blob/main/docs/integrations/01-mcps.md),
  [configuration](https://github.com/charmbracelet/crush/blob/main/docs/configuration/index.md).

## Any other tool

- It speaks streamable HTTP: give it `http://localhost:18080/mcp`, with no sign-in.
- It only starts programs (stdio): use `npx -y mcp-remote@0.21.1 http://localhost:18080/mcp`, or the bridge shown under
  [Claude Desktop](#claude-desktop).
- It has no MCP support: it cannot save chats this way. See the [browser extension](../chrome-extension/README.md)
  and [import](features.md).

## The tools the server offers

| For | Tools |
|---|---|
| Saving | `backup_prompt`, `save_note`, `promote_prompt_to_note` |
| Finding and reading | `search_prompts`, `get_prompt`, `list_conversations`, `get_conversation`, `search_code`, `search_highlights`, `search_notes`, `get_note`, `list_workspaces`, `list_notebooks` |
| Following up | `star_prompt`, `set_reminder`, `list_checklists`, `tick_checklist_item` |
| Tidying up | `suggest_change` (you approve each change in PromptBackup) |

No tool moves or deletes chats. What each one takes: [mcp/README.md](../mcp/README.md#tools).
