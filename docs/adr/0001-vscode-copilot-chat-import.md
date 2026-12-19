# 1. Importing the Copilot chats VS Code keeps on disk

Date: 2026-12-19. Story: PBACKUP-13. Status: accepted.

## Context

VS Code keeps every GitHub Copilot chat as a file under `%APPDATA%\Code\User` (`workspaceStorage\<id>\chatSessions`,
`globalStorage\emptyWindowChatSessions`, ...), in two formats: a JSON snapshot (`<sessionId>.json`, VS Code 1.99 to
1.108) and an append log (`<sessionId>.jsonl`, 1.109 on) whose records set, push and delete parts of the snapshot. Its
chat list shows only the newest sessions and none from a storage folder it no longer uses, so many chats are still on
the PC but out of sight. The app's service runs as LocalService and cannot read the person's `%APPDATA%`; the page
can, after the browser asks, through `<input type="file" webkitdirectory>` (as the Claude Code import does). A session
file can be hundreds of megabytes (tool results, file contents) while the service runs with `-Xmx512m`.

## Options

1. **Parse in the page, send finished chats as JSON.** No new upload format, but the format logic (log replay, which
   parts are the answer) lives in `app.js`, a large file read in the page's own thread, and the server would trust
   what the page made of it.
2. **One request per session file, parsed on the server** (like the Claude Code import). Simple, but the page would
   have to pick between copies of one session (two folders, `.json` and `.jsonl`) without reading them, and thousands
   of sessions mean thousands of requests.
3. **Batches of whole sessions, parsed on the server** (chosen). The page groups the files it may read by session id
   (from the file name) and sends a few sessions at a time: one JSON line describing the files, then their bytes as
   they are. The server reads each file into a temporary file, replays it, picks the copy VS Code would show and saves
   the chats through `PromptService.backup`.

## Decision

Option 3. Format knowledge sits in two classes with unit tests: `CopilotSession` (both session formats, the replay,
the answer text) and `VsCodeFolder` (a storage folder's `workspace.json` to a workspace name). The page only lists
files by their relative path, reads the session files and `workspace.json` files, and sends them in parts.

- Memory: the session is read with a streaming parser that never builds what the import does not use (the draft,
  queued requests, attachments, tool results, file edits, `result.metadata` except `resolvedModel`), so a large file
  costs time, not heap. Session files over 100 MB (the attachment limit) are counted as too large for now; the page
  never reads them. A part holds at most 20 sessions and about 8 MB (a larger session goes alone), with every copy of
  a session in the same part; the server takes at most 2,000 files and a 4 MB file list per part.
- Copies: candidates are ordered by where they are (a storage folder or a window without a folder before a transfer
  copy), then the newest file, then `.jsonl` before `.json`; the first one that reads is used. A copy that is too large
  or could not be read stops there (it is what VS Code shows); a damaged or unknown one falls back to the next.
- Already there: the content hash of `PromptService.backup`, plus `askedDuring` from the turn's start to just after it
  ended (never past the next turn's start), which finds a chat Copilot saved over MCP during that turn.
- "Folders VS Code no longer shows": a storage folder without `workspace.json`, with an `obsolete` marker, or one of
  several storage folders of the same project (the same decoded folder or workspace URI, any case for `file:` URIs)
  that is not the newest (by its `workspace.json` date).

## Consequences

A new endpoint pair, `POST /api/import/copilot/folders` (JSON) and `POST /api/import/copilot` (the batch), with the
same local-origin guard as every other endpoint; nothing reaches the internet. Sessions over 100 MB, and chats VS Code
1.98 and older kept only in `state.vscdb`, are not imported yet.
