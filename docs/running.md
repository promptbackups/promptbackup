# Running PromptBackup

Back to the [README](../README.md).

## Run from source (Spring Boot)

PromptBackup is a Spring Boot app: run it from source with Java 21 on Windows, macOS or Linux. On Windows this also
works where Smart App Control blocks the unsigned setup, because it only needs Java, Git and Docker, which are signed.
The same steps are on the website: https://promptbackups.com/source. The short version, with tests and fixes for
common problems: [QUICKSTART.md](../QUICKSTART.md).

Requirements: Java 21 (a JDK), Git, and a PostgreSQL 17 database (Docker starts one in step 1). Maven isn't needed:
the Maven wrapper (`mvnw`, `mvnw.cmd`) fetches it.

1. **Database** (choose your own password). Take the `-alpine` image: the standard `postgres:17` image no longer
   knows older time zone names such as `Asia/Calcutta`, which Java uses on Windows in India, and refuses the
   connection.

   ```bash
   docker run -d --name promptbackup-db --restart unless-stopped -e POSTGRES_DB=promptbackup -e POSTGRES_USER=promptbackup -e POSTGRES_PASSWORD=choose-a-password -p 127.0.0.1:18432:5432 -v promptbackup-db:/var/lib/postgresql/data postgres:17-alpine
   ```

2. **Code and settings.** The database settings go in an untracked `.env` in the directory you start the app from
   (the project root). With the database above, only the password is needed (Windows PowerShell; macOS and Linux in
   the comment):

   ```powershell
   git clone https://github.com/promptbackups/promptbackup
   cd promptbackup
   Set-Content .env 'DB_PASSWORD=choose-a-password'   # echo 'DB_PASSWORD=choose-a-password' > .env
   ```

3. **AI tools, once.** Build the war, then connect Claude Code, GitHub Copilot (VS Code, IntelliJ), Claude Desktop,
   Codex CLI and Gemini CLI for the current user (`--remove` at the end undoes it); restart them afterwards:

   ```powershell
   .\mvnw.cmd -q clean package -DskipTests                                      # ./mvnw -q clean package -DskipTests
   java -jar (Get-Item target\prompt-store-*.war).FullName setup integrations   # java -jar target/prompt-store-*.war setup integrations
   ```

4. **Start** it and open http://localhost:18080. It runs while the window is open; Ctrl+C stops it.

   ```powershell
   .\mvnw.cmd spring-boot:run   # ./mvnw spring-boot:run   (or: java -jar target/prompt-store-<version>.war)
   ```

5. **Browser extension:** in `chrome://extensions`, turn on Developer mode, click **Load unpacked** and choose the
   `chrome-extension` folder.

Without settings the app uses the database the Windows installer sets up (`127.0.0.1:18432`, database and user
`promptbackup`), which is also where step 1 puts its database. Other settings:

| Variable | Default | Meaning |
|----------|---------|---------|
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | `jdbc:postgresql://127.0.0.1:18432/promptbackup` / `promptbackup` / – | datasource (`.env` is read from the working directory) |
| `PORT` | `18080` | HTTP port |
| `SERVER_ADDRESS` | `127.0.0.1` | bind address — loopback only, the app has no authentication |
| `PROMPTSTORE_ALLOWED_HOSTS` | `localhost,127.0.0.1,[::1],::1` | browser `Origin` / `Host` values accepted (others get 403) |
| `UI_DIR` | `file:src/main/resources/static/` | UI served from source first, so edits show on refresh |
| `PROMPTSTORE_BACKUP_CRON` | `0 30 2 * * *` | when the nightly backup runs |
| `PROMPTSTORE_ATTACHMENTS_MAX_BYTES` | `104857600` (100 MB) | the largest image, video or audio file kept, uploaded or from an imported ChatGPT download; 1 to 1073741824 (1 GiB) |
| `PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES` | `17179869184` (16 GiB) | the most bytes of pictures and voice clips one import of a ChatGPT download keeps (it also stops at about twice the download's size) |
| `PROMPTSTORE_IMPORT_MAX_MEDIA_FILES` | `50000` | the most picture and voice clip files one import of a ChatGPT download keeps |

Flyway creates/updates the schema on startup. A size setting out of range stops the app at start with a message that
names it. The installed app reads these from `%ProgramData%\PromptBackup\.env` (lines added below the database login
stay through updates; restart the PromptBackup service after a change).

## Install on another PC (no Java, no database needed)

`installer\build.ps1` builds **`PromptBackup-Setup-<version>.exe`**: one wizard that installs the app with its own
Java runtime and its own PostgreSQL 17 as Windows services (http://localhost:18080, starts with Windows), connects
the installing user's AI tools (Claude Code, GitHub Copilot, Claude Desktop, Codex CLI, Gemini CLI), and ships the
Chrome extension. Busy ports
can be changed on a Ports page. Updates keep the data and the ports; uninstalling asks before deleting the data. See
[installer](../installer/README.md).

## Run as a Windows service / save notes from the browser

- **Windows service** — the Windows setup installs PromptBackup as a service that starts with Windows and restarts
  after a failure; when the app runs out of memory it ends at once (`-XX:+ExitOnOutOfMemoryError`) and Windows starts
  it again, and the page and AI tools are told "PromptBackup ran out of memory", not that the database is down (when
  PostgreSQL runs out, "PromptBackup's database ran out of memory"). After 3 unexpected stops in a row, each less than
  10 minutes after it started, it starts with its background work paused (code library, keys and passwords check,
  checklists, automatic tags) and says so at the top of the page, until it starts again after a normal stop. From a
  build without the setup: `installer\scripts\install.ps1` (see [installer](../installer/README.md)).
- **Backups** — every night at 02:30 the app writes a gzip JSON export (all workspaces, notebooks, prompts, notes and
  stored images/videos) to its `backups` folder. Nothing is deleted automatically: backups stay until you delete them
  in **Backup & restore** (sidebar), which also shows **Space used** (what the chats, the notes, the stored images,
  video and audio and Recently deleted take, and the ten largest files with the chats and notes that show each, one
  click away; nothing is deleted from there), backs up now, downloads an export, and restores a backup or an uploaded
  export (a merge: nothing is deleted, duplicates are skipped). Backups and restores of any size and any number of chats
  fit in the installed service's 512 MB heap: a backup is written as it is read, a picture 128 KB at a time, and a
  restore reads the file twice, first everything but the pictures (so a damaged file restores nothing), then the
  pictures one at a time, and holds one lock per workspace, not per chat (while it runs, a chat saved into one of its
  workspaces waits until it ends); an uploaded export must be gzip or JSON and is first saved in the backups folder,
  which needs room for it. Backups and every file a restore writes there (an upload, a copy, each picture) leave 256 MB
  free on its drive: checked when made and every 8 MB, else nothing is written or restored. When a backup fails, the
  page (and **Back up now** at once) says when and why (out of memory, stopped while writing, disk full or almost full,
  database unreachable or out of memory, or what the file system said) until one is written again, also after a restart.
  It imports ChatGPT and Claude history downloads too (a ChatGPT download keeps its pictures and voice clips, shown
  where they were in the chat; importing it again fills them into chats imported before; the ones the download lacks
  stay `[image not imported]`, and **Show the chats with missing pictures** lists those chats), the **Copilot chats VS
  Code keeps** (**Import from VS Code (GitHub Copilot)**: choose
  `%APPDATA%\Code\User` and each request with Copilot's answer becomes a chat with its date and model, in the
  workspace of its project folder, also from folders VS Code no longer lists; what Copilot saved itself through the
  MCP server isn't added twice, and importing again adds only what is new; a session file can be gigabytes, since
  only its chat is kept, and the page says how far a large one has got; a session whose requests and answers alone
  pass 100 million characters, or with one request and its answer over 50 million, is reported as too large and not
  imported),
  and **Claude Code sessions**: choose the `.claude\projects` folder (Claude Code deletes sessions after 30 days
  unless its `cleanupPeriodDays` setting says otherwise) and
  each message you typed, with Claude's reply, becomes a chat in the workspace of its project; importing again adds
  only what is new, and what Claude Code already saved through the MCP server isn't added twice. Once **PromptBackup -
  Connect AI tools** has connected Claude Code, its own SessionEnd hook keeps every session by itself when it ends,
  before Claude Code can delete it, and keeps the sessions still on the PC the first time: the hook hands each session
  to the app on 127.0.0.1 only and returns at once. Backup & restore says when the last one was kept and what it added,
  with **Turn off** (the hook then takes itself out of Claude Code when the next session ends). An imported chat
  leads back to the original: **Open in ChatGPT** or **Open in Claude** (with **Copy link**) under the open chat and
  while reading it on one page opens that conversation in your browser, and a Claude Code session has **Copy resume
  command** (`cd '<project folder>'; claude --resume <session id>`). They are built only from the id the service
  itself made (a UUID), show nothing for other chats, and open only on your click: the app sends nothing.
- **A second copy of the backups** — so a failed or stolen disk, or a fresh install of Windows, can't take the chats
  and every backup at once: in **Backup & restore**, **Also keep a copy in…** takes a folder on another drive, a USB
  drive, or a folder OneDrive or Google Drive syncs (not a network drive or folder, not Google Drive's own `G:` drive:
  a folder inside My Drive with Google Drive set to Mirror files, and no symbolic link on the way, which could lead to
  another computer). After each backup the app copies it there,
  reads the copy back and checks its size and SHA-256. If the drive isn't plugged in, the copy waits and is made when
  it is back; after 7 days without a copy the page says so. **Back up now** waits at most 20 s for the copy, then says
  it is still being made. Nothing there is deleted unless **Keep only the newest N copies** is ticked, and then only
  older copies this PC made. The same section lists the backups in that folder, **Made by** "This PC" or "Another PC
  or an earlier install", to restore on a new PC or after Windows was reinstalled; one this PC didn't make is restored
  only after you confirm. On Windows the service can't write to your own folders at first: **PromptBackup - Allow
  backup copies** in the Start menu asks Windows for permission and lets the app's service write to that one folder
  only (an empty folder, or one holding only PromptBackup's backups): it adds the service's one entry without Windows
  working out the folder's permissions again, checks that nobody else's access changed, and otherwise puts every
  permission back as it was. A sync app uploads the copies, with every chat and note in them, to its own cloud;
  PromptBackup only writes the file. How it works: [docs/architecture.md](architecture.md).
- **Database outages** — the app starts and keeps serving the UI while PostgreSQL is unreachable; the API and MCP
  answer `503 Database unavailable`, the UI shows a banner, and migrations retry every 15 s until it is back.
- **Chrome extension** — load `chrome-extension` unpacked: a **Save note** button on ChatGPT, Gemini, Claude.ai,
  Copilot and Perplexity answers, plus right-click **Save selection to PromptBackup** on any page. A saved answer keeps
  copies of its images, videos, charts and diagrams (stored in PromptBackup and shown inside the note) and lists its
  sources. See [chrome-extension](../chrome-extension/README.md).

## Automatic backup — one-time setup

`node integrations/install-backup-integrations.mjs` (after `mvn package`; it runs the app's
`setup integrations` task) sets up Claude Code for every project (CLI, IntelliJ plugin,
VS Code: user-level MCP server, `~/.claude/CLAUDE.md` instructions, pre-approved tools) and GitHub Copilot in VS Code
(with it the Copilot CLI, which reads the same `~/.copilot/mcp-config.json`) and IntelliJ (MCP server +
instructions): each answer is backed up with `backup_prompt`, plus "save this as a note" everywhere. It connects
Claude Desktop, Codex CLI (`config.toml` and `AGENTS.md` in `~/.codex` or `CODEX_HOME`) and Gemini CLI
(`settings.json` and `GEMINI.md` in `~/.gemini`) too: [connect-ai-tools.md](connect-ai-tools.md). Run from the installed
app on Windows, it also adds a Claude Code SessionEnd hook
(`scripts\keep-claude-code-sessions.ps1`, beside the person's own hooks) that hands each session to the app when it
ends; `setup integrations --remove --only CLAUDE_SESSION_HOOK` takes that hook out alone. Details: [integrations/claude-code](../integrations/claude-code/README.md).

## Automatic backup (MCP)

| Client | Files | Guide |
|--------|-------|-------|
| Claude Code | `.mcp.json`, `CLAUDE.md`, `settings.json` (tool approvals) | [integrations/claude-code](../integrations/claude-code/README.md) |
| Copilot Chat (VS Code) | `.vscode/mcp.json`, `.github/copilot-instructions.md` | [integrations/copilot](../integrations/copilot/README.md) |

The instruction files tell the agent to call `backup_prompt` after every answer with the prompt and its full answer
verbatim (identical exchanges are deduplicated per workspace), to save notes only when asked, and to use the search
tools for recall. Eighteen tools: `backup_prompt`, `search_prompts`, `get_prompt`, `list_workspaces`, `list_notebooks`,
`save_note`, `search_notes`, `get_note`, `promote_prompt_to_note`, `star_prompt`, `set_reminder` (the day the user
wants to come back to an answer: `on` yyyy-MM-dd or `days` from today, `remove: true` takes it off), `search_code` (code blocks of earlier
answers, exactly, so an agent can reuse them), `search_highlights` (the passages the user marked, newest first, word
for word with their notes, days and chats: `kind: "decision,question,dead_end"` is a project's record of decisions,
open questions and dead ends, for an agent to read when it starts work there and not to go down a dead end again;
the marks the user said no longer hold come only with `outdated: true`, each with `outdatedAt`), `list_conversations` and `get_conversation` (an earlier conversation
from any AI tool, found by its name or first question, or the largest first with the bytes and files each takes, or for a tidy-up only the short ones nothing was added to for months (`atMostQuestions`, `quietForMonths`), each with its chats for `suggest_change` to offer deleting, and read word for word, oldest question first, in parts of about
30,000 characters, with the chapters its user named; `from: -5` reads its last five questions, so an agent can pick up
where it left off) and `suggest_change` (a change to the user's chats for them to approve: move chats to a
workspace, name a conversation, delete chats, mark a passage of a chat as a decision, an open question or a dead end
(`mark`: its words as `quote`, found in the chat whatever markdown lies between them, with a `note`), or say marks no
longer hold (`outdated`: the `id` each mark carries), with why; it changes nothing until the user applies it under
Suggestions), `list_checklists` and `tick_checklist_item` (what is left on the checklists in the user's answers, each
item with its place and `key`, and ticking one off once it is done: only the tick changes, never the answer, and the
app shows which AI tool ticked it; paged, at most 20 answers and 50 items of each at a time) — no tools that move or
delete chats (that is the user's to do, in the app or its API). A chat that
`search_prompts`, `get_prompt` or `get_conversation` gives carries `marks`: the passages its user marked in it, each
with its `id`, a `decision`, `question`, `dead_end` or `highlight`, word for word (cut to 300 characters) with the user's note, in
the order of its text (a search result carries up to five, its decisions, open questions and dead ends before plain
highlights; a chat read whole up to 50; `marksMore` says how many more), so an agent goes by them over the chat's own words;
a mark that no longer holds (a decision replaced or reversed, a question answered) has `outdatedAt`, so the agent
doesn't build on it. Every
prompt of the prompt library is also an MCP prompt, which AI tools offer as a slash command
(Claude Code: `/mcp__prompt-backup__<name>`, e.g. `/mcp__prompt-backup__security-review src/App.java`); its
`{{fields}}` are the prompt's arguments, and a field left out keeps its placeholder; the first line of its description
(else of its text), cut to 120 characters, describes it, and each `prompts/get` that works counts as a use. `/sse` clients hear when the list
changes; `/mcp` clients see changes when they next connect.
Every client is set up with streamable HTTP (`"type": "http"`, `http://localhost:18080/mcp`; stateless, so connections
survive app restarts); the setup also switches older SSE entries over. SSE (`/sse`) stays available only for clients
without streamable HTTP.

This repository already contains a root `.mcp.json` and `CLAUDE.md`, so Claude Code sessions here back themselves up.
