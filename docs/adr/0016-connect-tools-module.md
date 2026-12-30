# 16. One module for the per-tool connection settings

- Status: accepted (PBACKUP-48)
- Date: 2026-12-30

## Context

The settings that connect an AI tool to PromptBackup differ from tool to tool and change often. They were written out
in the guide, in the Windows setup and in `integrations/`, and the app showed only the `/mcp` address. The app's
Connect page needs them for every tool, with the address it is open on; the cloud account page will need them with a
token (PBACKUP-49).

## Decision

| Option | For | Against |
| --- | --- | --- |
| **A dependency-free ES module in `static/`, imported by the page (chosen)** | Pure functions, tested in Node; the cloud page imports the same file; no request, no new API | `app.js` is no longer the only script file of the UI |
| Inside `app.js` | No import | The cloud page cannot use it without starting the app |
| Java, served by an API | One source for the setup too | A new endpoint in both editions for text that never changes while running; `Integrations` writes files for four tools only, in its own shapes |

`static/connect-tools.js` holds each tool's settings, instruction, check and whether its connection was tested.
`connectGuide(id, { server, token, serverName })` returns them as data; each page draws them itself. `app.js` imports
only this module, and the module imports nothing and calls nothing.

It is the source for the ready-made files under `integrations/<tool>/`
(`node integrations/write-ready-made.mjs`). Tests fail when a file, or a JSON example in
`docs/connect-ai-tools.md`, differs from it.

## Consequences

- A change to a tool's settings is made in the module, then the files are written again and the guide is corrected.
- The page names the Windows setup only where it can help: `/actuator/info` says `windowsSetup` when the setup's script
  for "Connect AI tools" stands beside the app, and the address the page is open on must be this computer's.
- The module sits at the root of `static/` because the cloud edition serves only such files without sign-in.
- `setup/Integrations.java` still has its own copy of the settings for the tools the Windows setup connects; nothing
  checks the two against each other.
- With a token the settings hold the token itself, not an environment variable's name, so PBACKUP-49 has to decide
  whether a tool that can read a variable should be given one instead. No file is ever produced with a token.
- A tool counts as tested only when the tool itself connected with the settings as shown. A changed entry loses the
  mark until it is tried again (Gemini CLI, when `httpUrl` became `url` with `type`).
