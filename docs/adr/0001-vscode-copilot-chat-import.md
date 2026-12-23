# 1. Importing the Copilot chats VS Code keeps on disk

Date: 2026-12-19, revised 2026-12-22 after review. Story: PBACKUP-13. Status: accepted.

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

- Memory: the session is read with a streaming parser that keeps only the fields the import uses (a list per level:
  session, request, message, result, answer part) and skips the rest unread (the draft, queued requests,
  attachments, tool results, file edits, and the text of parts that aren't answer text, thinking among them), so a
  large file of tool output costs time, not heap. Skipped texts may be any length; kept data nested over 500 levels is
  damaged, with that reason (the parser itself allows 100,000, which skipping needs). What is kept does cost heap, so
  it is capped: a text, or a request and its answer together (VS Code writes an answer in parts), over 50,000,000
  characters, or more than 100,000,000 kept in all, makes the session too large (see "Large sessions" below).
- Copies: candidates are ordered by where they are (a storage folder or a window without a folder before a transfer
  copy), then the place with the newest file; within a storage folder `.jsonl` before `.json`, within the places of
  windows without a folder the newest file. The first one that reads is used. A copy that could not
  be read stops there (it is what VS Code shows); a damaged or unknown one falls back to the next.
- Already there: the content hash of `PromptService.backup`, plus `savedDuring`: the same question saved by Copilot
  itself (its source, in any case, starting with `copilot-`, `ChatService.tools()`: its MCP backups, `copilot-mcp`; or
  `mcp`, `ChatService.unnamed()`: a backup naming no source, as every Copilot backup was before its instructions asked
  for `copilot-mcp`) or by an earlier import of the same session (this import's source and the session's conversation
  id, or a chat it took), whatever the question's length, from the turn's start to 30 seconds after it ended, or 10
  minutes when VS Code doesn't say, never past the next turn's start. Another AI tool's answer to the same question
  never counts (the question asked of Claude Code side by side: a second copy is better than an answer lost), nor does
  a chat added by hand (`manual`) or another import's or an export's chat. The Claude Code import uses the same rule
  with `claude-code-` (its MCP backups and the old Stop hook's `claude-code-hook`) and no unnamed source, so the two
  never take each other's chats. Counting `mcp` as Copilot's keeps the import from adding a second copy of almost
  every earlier Copilot backup; the cost, accepted: another AI tool naming no source, asking the same question in the
  same workspace while a Copilot request ran, is taken for Copilot's, and Copilot's own answer is not added. Of
  several, the session's own comes first, then the one with the same answer, then the one saved nearest the turn's
  end. One chat stands for one request at most: within a part by the run's taken set, and for an AI tool's chat across
  parts and imports by a row in `import_match` (V44: the chat's id, this import's source and the session id; the chat
  itself never changes, and the row goes with the chat). A chat with a request's exact text that `backup` finds is
  claimed the same way, unless another AI tool saved it (`ChatService.otherTools()`, any case: Claude Code's own chat
  stays for Claude Code's import to find) or an import did.
- Workspace: the storage folder's project; a session imported before keeps the workspace it went to, wherever its
  file is now (a moved chat, a folder saved as a workspace).
- Not finished: a request waiting for input is always left for the next import; one still being answered, or
  cancelled within 5 minutes of the file's date, waits while VS Code wrote the file in the last 5 minutes.
- What is saved: requests VS Code or an extension sent (`isSystemInitiated`, `requestHiddenFromTranscript`) with the
  tag `sent-by-vs-code`; the title VS Code gave the session, else the first line (200 characters at most) of the
  first message typed that can be saved; the model resolved, else the one chosen, else the one auto mode picked
  (never "auto" or "copilot/auto" itself, wherever VS Code wrote it).
- Errors stay with what they are about: a chat whose question or answer holds a null character, or one the database
  turns down (a data integrity error), is skipped; a null character in a detail drops only that detail (the file's
  name stands for the session id, the title falls back to the first message, the model or working directory is left
  out, a folder name sends the chats to the no-folder workspace); a file not named like a session is counted as
  unknown; a chat that fails is skipped and the session's others go on, a session that fails before its chats is
  counted as damaged (each logged once per part), and the other sessions go on; any other database error (the database
  down, or a query failing for every session) fails the part. The page counts a part the service turns down (4xx) and
  goes on, and stops when the service can't be reached, fails, or won't let the page in (403, the local-origin guard).
  Under the summary it lists sessions VS Code hadn't finished writing and chats holding a text VS Code had shortened
  ("value truncated for persistence"); answer parts of unknown kinds are only counted in the answer and the log.
- "Folders VS Code no longer shows": a storage folder without `workspace.json`, with an `obsolete` marker, or one of
  several storage folders of the same project (the same decoded folder or workspace URI, any case for `file:` URIs)
  that is not the newest (by its `workspace.json` date).

## Consequences

A new endpoint pair, `POST /api/import/copilot/folders` (JSON) and `POST /api/import/copilot` (the batch), with the
same local-origin guard as every other endpoint; nothing reaches the internet. Chats VS Code
1.98 and older kept only in `state.vscdb` are not imported yet. A request left waiting for input is not imported
while it waits. Every copy of a session is in the same part. Within a part a chat holding a request's answer word for
word goes to that request first, whichever session comes first; the other requests then pair by time and the ranking
above. Across parts the first session imported takes an AI tool's chat that requests of two sessions could both be
(the same question in overlapping times), and the other saves its own answer: every request keeps a chat, but when the
chat was in fact the other one's, the first one's own wording is the one not kept. `import_match` doesn't travel with
backups or come back with a chat restored from Recently deleted: an import after that pairs again, and a session's own
chats come first, so a request that saved its own answer keeps it. `V44__import_match.sql` is numbered after
PBACKUP-14's `V43__backup_copies.sql`, which this branch doesn't hold: PBACKUP-14 merges and ships first or in the
same release, because Flyway (no out-of-order migrations) would refuse to start once V43 reached a database already at
V44.

## Large sessions (PBACKUP-20)

A session file can be a gigabyte, almost all of it tool output, more than a browser holds in one string and more than
the service's memory. Options: (1) upload in chunks with server-side state to resume: progress comes free, but it adds
a protocol, stored state and its clean-up; (2) parse the request as it arrives, with no temporary copy: progress is
exact, but choosing between copies of a session needs a second read, and a cut file needs its end; (3, chosen) keep
the batch endpoint and its temporary copy, and let the page put a large `File` into the part's `Blob` as it is, so the
browser streams it from disk, with `XMLHttpRequest` for upload progress. The part is refused with 507 before any copy
when the temporary drive hasn't room for it and 256 MB besides. Progress is what has been sent; reading and saving the
chats follows, and the page says so. `mvn test -Pcopilot-heap-test` imports made-up sessions of 1 GB in both formats
with a 256 MB heap.

The bound is on the chat, not the file. Without it, 30 answers of 10,000,000 characters ran the 512 MB service out of
memory, which ends it (`-XX:+ExitOnOutOfMemoryError`). A session may keep 100,000,000 characters (each kept object or
list counting 64); a log is counted again as it is replayed, so what a later line replaces costs nothing. A session
over it is reported as too large and the service goes on. `mvn test -Pcopilot-cap-test` imports sessions just under
it, and a cut and a whole copy of one together, in 512 MB. Accepted: a session whose requests and answers alone are
larger is not imported; saving turn by turn while reading would lift the cap, at the cost of choosing between copies
before they are read. Near the cap the import needs those 512 MB, not 256.

## Cut short and interrupted imports (PBACKUP-25)

A file that ends partway keeps what is complete: in a `.json` snapshot, or the `.jsonl` line the file ends in, the
requests read whole (a pushed one replaces one with its id); a line that was writing into an answer adds nothing and
marks that request as still running, so it waits while the file is fresh, like any running request. A snapshot counts
as cut when the parser runs out of input, or fails within its last bytes (a word or number cut off); damage earlier in
the file is still damage. Nothing new is stored to resume an import: running it again skips what is there (content hash
and `savedDuring`).

A snapshot cut short (a `.json`, or a `.jsonl`'s first line) holds only part of its session, so the copies after it are
read too, up to a whole one, and merged by request id (the finished one where only one is, else the newer copy's) in
time order; with no whole request it is damaged, so the next copy is read.

A half answer an earlier import saved is completed by a later one (`PromptService.fillInImported`) when the request is
finished, the stored answer is the start of the new one or empty, and the chat was never edited
(`updated_at = created_at`, so nothing the person changed or blanked out comes back). Only chats the import saved: an
AI tool's chat is never rewritten. Temporary copies are deleted when the part ends or fails. Each running instance keeps them in a folder of
its own in the temporary folder, held by a file lock, so a start deletes the folders whose lock is free (a stopped
instance's) and never another running one's; loose copies an earlier version left go once they are an hour old.
