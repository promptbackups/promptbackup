# 15. Connecting Codex CLI and Gemini CLI from the setup

Date: 2026-12-30. Story: PBACKUP-50. Status: accepted.

## Context

The setup is to connect Codex CLI and Gemini CLI as it does the other tools: keep what is in their files, leave a file
with comments or one it can't read, keep a `prompt-backup` that reaches another computer, and take out only its own.
Neither tool was installed where this was built: the formats come from their documentation and source code.

Codex keeps its MCP servers in `config.toml` (TOML; no TOML library is in the app, and none is added). Gemini CLI keeps
them in `settings.json`.

## Options for Codex's `config.toml`

1. **`codex mcp add` and `codex mcp remove`.** Codex writes its own format. But it writes every `[mcp_servers.*]` table
   again, which drops the comments and the settings it does not know from the person's other servers
   ([openai/codex#45432](https://github.com/openai/codex/issues/45432), open, seen in 0.180.0). It also needs the CLI
   on the `PATH`.
2. **Edit the text ourselves** (chosen): add our table at the end, change our own value in place, cut our own lines.
3. **Never write it**, only say what to add. Simple, but the story asks the setup to connect Codex.

## Decision

Option 2 (`CodexConfig`, with a small reader of TOML's structure, `Toml`):

- Every byte outside `[mcp_servers.prompt-backup]` (and, on removal, the tables below it) stays as it was.
- The file is left, with what to add by hand, when it has comments, is not TOML or UTF-8, or has `mcp_servers` or
  `prompt-backup` written another way (an inline table, dotted keys, a list). Comments would survive an addition at the
  end; they are refused because the story says so.
- "Not TOML" covers what Codex would refuse to load, such as a key or table defined twice or a date that does not
  exist. Inline tables over several lines (TOML 1.1) are read, as Codex reads them. An edit is read back before it is
  written.
- In an instruction file, only a marker line followed by the "Prompt Backup" heading and closed by the next marker line
  is replaced or removed. Markers that do not clearly say that leave the file, with a to-do. Taking whatever lay
  between the first two markers, as before, let one stray marker cost the person the text below it. This holds for
  every tool's instruction file.
- `AGENTS.md` gets the instruction, and `AGENTS.override.md` too when it has text, since Codex then reads it instead.
  An empty override is left empty: filling it would hide `AGENTS.md`.
- Codex counts as installed when its folder (`~/.codex`, or `CODEX_HOME`) is there, or npm's `codex.cmd`.

For Gemini CLI:

- The entry is `{"url": "<address>/mcp", "type": "http"}`, what `gemini mcp add --transport http` writes. Checked in
  the CLI's source (`mcp-client.ts`, 2026-12-30): `type` is read from **0.21.0** (16 December 2025) on, and `httpUrl` is
  deprecated but still read, before `url`. Its documentation page still shows `httpUrl`.
  - `httpUrl` would also suit older versions, but the current CLI may drop it. Older than 0.21.0 reads `url` as SSE, so
    there `prompt-backup` fails to connect until Gemini CLI is updated (it updates itself by default).
  - An entry that already reaches this address is left as written, `httpUrl` included. A repointed one loses `httpUrl`,
    which would otherwise win over the new `url`.
- The instruction goes into `GEMINI.md`, or the first file `context.fileName` names when `GEMINI.md` is not among them.
- Gemini CLI counts as installed when `~/.gemini/settings.json` is there (or in `GEMINI_CLI_HOME`), or npm's
  `gemini.cmd`. The folder alone does not count: Antigravity uses it too, and Antigravity is not covered.

A step left to the person must leave the file valid when followed: an entry that is there is changed, never written a
second time, and `mcp_servers` written as one value gets the server inside that value. A `settings.json` the setup made
is recorded, and uninstalling deletes it when nothing but an empty list of servers is left, since the file alone makes
Gemini CLI look installed.

As for Copilot's file: a file that can hold keys is replaced, never written into, and no text of it goes into the log.
The setup pre-approves nothing in either tool: it writes no approval setting of Codex or Gemini CLI, and keeps one the
person wrote in our entry. [connect-ai-tools.md](../connect-ai-tools.md) says how to allow `backup_prompt` alone in
Gemini CLI, and why not to set `"trust": true`.

## Consequences

- A person with comments in `config.toml` or `settings.json` adds two lines by hand.
- Antigravity reads `~/.gemini/GEMINI.md`: after Gemini CLI is connected it sees the instruction too.
- To check on a real install: the first backup from each tool, and that `codex mcp list` and `gemini mcp list` show
  `prompt-backup`.
- A change of either format is a change here; a Codex file the reader can't read is left alone, so it fails safe.
