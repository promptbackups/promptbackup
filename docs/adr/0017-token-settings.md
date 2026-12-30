# 17. Settings with a token, on the cloud account page

- Status: accepted (PBACKUP-49)
- Date: 2026-12-30

## Context

A token made on the account page was turned into a command for Claude Code only. The other AI tools send it in their
own ways, some not at all. `static/connect-tools.js` ([ADR 0016](0016-connect-tools-module.md)) already knows each
tool; the token is shown once and must not end up in the browser's storage, in an address or in a committed file.

## Decision

The account page imports the module and draws it with `cloud-static/tool-guide.js`.

| Option | For | Against |
| --- | --- | --- |
| **Draw the module's data in a small module of the cloud's own (chosen)** | The page stays small; tested in Node; nothing of the app's page is loaded | The app and the account page each draw the data their own way |
| Import the drawing from `app.js` | One drawing | `app.js` starts the whole app when loaded |
| Make the settings on the server | One place for the token | A new endpoint that handles tokens, for text the browser can make |

- **A token changes the entry, not only the address.** Each tool has `signedIn(c)`, its entries with a token. A test
  holds each of them to the entry without a token plus the header.
- **Only verified forms.** Verified means the tool's documentation or source shows how to send
  `Authorization: Bearer <token>` to a remote server. A tool with none has `noToken`, and the page shows its reason and
  no settings. Nothing was tried against a tool with a token, so none is marked as tested.
- **Variables and prompts beside the literal token.** Where a tool can read a variable, its settings name
  `PROMPTBACKUP_PAT`: Gemini CLI reads a variable with `TOKEN`, `KEY` or `AUTH` in its name as empty. Claude Code
  leads with the command that saves the token for all projects, as a backup should cover every project.
- **The bridge is pinned** (`mcp-remote@0.21.1`): it is given the token, so a new version is taken on purpose, not the
  next time a tool starts. Its own dependencies are not pinned by this. A program that keeps running is given the token
  in its environment, never on its command line.
- **The server is `prompt-backup-cloud`**, so it does not replace the desktop app's `prompt-backup`.
- **The token stays in the page.** It is in memory and in the text on screen, never in storage or an address, and is
  removed on `pagehide`, so Back does not bring it up again. Blocks that hold it say not to share the file.
- **No change to the page's Content-Security-Policy**: the two modules are files of our own, served like the page's
  other scripts. No new data is collected.

## Sources

Read on 30 December 2026.

| Tool | With a token | Source |
| --- | --- | --- |
| Claude Code | `--header`; `${VAR}` in `.mcp.json` | https://code.claude.com/docs/en/mcp |
| Claude Desktop | custom connector request header; `mcp-remote --header` | https://claude.com/docs/connectors/custom/add-unlisted, https://github.com/punkpeye/mcp-remote |
| GitHub Copilot in VS Code | `${VAR}` in Copilot's file; `${input:}` in VS Code's older file | https://code.visualstudio.com/docs/agents/reference/mcp-configuration |
| Visual Studio | none shown: see below | https://learn.microsoft.com/en-us/visualstudio/ide/mcp-servers |
| Cursor | `${env:VAR}` | https://docs.grok.com/build/agents-window/mcp |
| Windsurf | literal | https://docs.devin.ai/cli/extensibility/mcp/configuration |
| Codex CLI | `bearer_token_env_var`, `http_headers` | https://learn.chatgpt.com/docs/extend/mcp |
| Gemini CLI | `${VAR}` | https://github.com/google-gemini/gemini-cli/blob/main/docs/tools/mcp-server.md |
| Antigravity | literal | https://antigravity.google/docs/mcp |
| Cline | literal; `${env:VAR}` in the VS Code extension | https://docs.cline.bot/mcp/mcp-overview, `apps/vscode/src/utils/envExpansion.ts` |
| Zed | literal | https://zed.dev/docs/ai/mcp |
| JetBrains AI Assistant | no headers documented: the `mcp-remote` bridge | https://www.jetbrains.com/help/ai-assistant/mcp.html |
| Junie | literal | https://junie.jetbrains.com/docs/junie-cli-mcp-configuration.html |
| Copilot in IntelliJ | `requestInit.headers` | https://github.com/github/github-mcp-server/blob/main/docs/installation-guides/install-other-copilot-ides.md |
| Kiro | `${VAR}`, once approved | https://kiro.dev/docs/mcp/configuration/ |
| OpenCode | `{env:VAR}` | https://opencode.ai/docs/mcp-servers/ |
| Android Studio | literal | https://developer.android.com/studio/gemini/add-mcp-server |
| Eclipse, Xcode (GitHub Copilot) | `requestInit.headers`, literal | https://github.com/github/github-mcp-server/blob/main/docs/installation-guides/install-other-copilot-ides.md |
| Neovim (MCP Hub) | `${VAR}` | https://github.com/ravitemer/mcphub.nvim/blob/main/doc/mcp/servers_json.md |
| Theia IDE | `serverAuthToken`, literal; Theia adds `Bearer` | https://github.com/eclipse-theia/theia/blob/master/packages/ai-mcp/README.md |
| Emacs (mcp.el) | `:token`, literal | https://github.com/lizqwerscott/mcp.el/blob/master/Readme.org |
| Warp | literal; its docs show variables for `env` only | https://docs.warp.dev/agents/capabilities/mcp/ |
| Qwen Code | `${VAR}` | https://github.com/QwenLM/qwen-code/blob/main/docs/users/configuration/settings.md |
| Kilo Code | `{env:VAR}`, in the user's own file only | https://kilo.ai/docs/automate/mcp/using-in-kilo-code |
| Pi | `${VAR}` | https://github.com/earendil-works/pi/blob/main/packages/coding-agent/docs/mcp.md |
| Goose | literal; variables in headers are in its source only | https://github.com/aaif-goose/goose/blob/main/documentation/docs/guides/config-files.md |
| Factory Droid | `${VAR}` | https://docs.factory.com/harness/mcp.md |
| Amp | `${VAR}` | https://ampcode.com/docs/markdown/customize/mcp |
| Crush | `$VAR` | https://github.com/charmbracelet/crush/blob/main/docs/integrations/01-mcps.md |
| ChatGPT (not offered) | OAuth or no sign-in only | https://developers.openai.com/api/docs/guides/developer-mode |

**Visual Studio** stays without settings. Microsoft's page shows an address and OAuth only. GitHub's page "Setting up
the GitHub MCP server" does show a `Headers` field and a `requestInit.headers` entry for Visual Studio; it was not
confirmed for another server. Trying it once in Visual Studio is enough to add the settings.

## Consequences

- A change to a tool's settings has two places in `connect-tools.js`: `settings` and `signedIn`.
- The token forms are only as good as their sources until each tool is tried against the cloud.
