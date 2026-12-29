# Architecture

How PromptBackup is put together, drawn from the code as it is. Each diagram has a few sentences on what it shows
and why it is built that way. Decisions that shape the code have their own records in [adr/](adr/).

- [Context](#context): the product, the people and programs around it
- [Building blocks](#building-blocks): what runs inside the app and where it keeps things
- [Key flows](#key-flows): saving a chat, a backup and its second copy, restoring a backup, the allow step, restoring
  a copy, importing from VS Code, importing a ChatGPT download with its pictures, the prompt library
- [Data: what 1.26.0 adds](#data-what-1260-adds)
- [Data: what 1.27.0 adds](#data-what-1270-adds)
- [Deployment](#deployment): where each part runs, and checks after an update

## Context

```mermaid
flowchart LR
    person(["Person who chats with AI tools"])
    subgraph pc["The person's computer"]
        app["PromptBackup<br/>app and its own database"]
        tools["AI tools<br/>Claude Code, GitHub Copilot,<br/>Claude Desktop and others"]
        ext["PromptBackup<br/>Chrome extension"]
        files[("Files the person picks<br/>VS Code's Copilot chats,<br/>a ChatGPT or Claude download")]
        copies[("Folder of copies<br/>another drive, a USB drive<br/>or a synced folder")]
        syncapp["Sync app<br/>OneDrive, Google Drive"]
    end
    site["promptbackups.com<br/>download site"]
    aisvc["AI services<br/>run by other companies"]
    cloud["The sync app's cloud"]
    person -->|"browser, localhost:18080"| app
    tools -->|"MCP: backup_prompt, search, read"| app
    ext -->|"Save note, to localhost only"| app
    files -->|"picked by the person, sent by the page"| app
    app -->|"a checked copy of each backup"| copies
    syncapp -.->|"watches the folder"| copies
    syncapp -.->|"uploads, under its own policy"| cloud
    tools -.->|"the conversation, under their own policy"| aisvc
    person -->|"downloads the setup"| site
```

PromptBackup runs on the person's own computer and talks only to programs on that computer: the browser, AI tools
over MCP and the Chrome extension. The app itself has no accounts and connects to the internet only when its user turns
on [Sync to cloud](cloud.md) ([the promises](legal/README.md)); it is off until then. Imports are files the person picks
in the page; the browser asks before the page may read a folder, and the page sends the files only to PromptBackup.
Dotted lines are traffic PromptBackup does not make. If the person picks a synced folder for the second copy of the
backups, the sync app uploads those copies; the [privacy policy](legal/privacy-policy.md) says so under "The
PromptBackup app".

## Building blocks

```mermaid
flowchart TB
    subgraph clients["Programs on this PC"]
        ui["Web UI<br/>static/app.js, connect-tools.js"]
        aitools["AI tools"]
        allow["Start menu item<br/>Allow backup copies<br/>allow-backup-copies.ps1"]
    end
    subgraph app["PromptBackup app (Spring Boot)"]
        rest["REST API /api"]
        mcp["MCP server /mcp and /sse"]
        features["Features: prompt, note, search,<br/>tagging, code, secret, trash and more"]
        subgraph imports["chatimport package"]
            chats["ChatImportService<br/>ChatGPT, Claude, Claude Code"]
            gptmedia["ChatGptFiles, ChatGptMedia<br/>the pictures in a ChatGPT .zip"]
            copilot["CopilotImportService<br/>CopilotSession, VsCodeFolder"]
        end
        subgraph stored["attachment package"]
            attach["AttachmentService<br/>StoredFile: 128 KB at a time"]
        end
        subgraph backup["backup package"]
            files["BackupFiles<br/>nightly at 02:30 and Back up now,<br/>why the last one failed"]
            service["BackupService<br/>streamed export, two-pass restore"]
            copiesbox["BackupCopies<br/>own thread: backup-copies<br/>check every 5 minutes"]
            copier["BackupCopier<br/>write, read back, rename"]
        end
    end
    db[("PostgreSQL 17<br/>chats, notes, files,<br/>backup_copies, backup_copy_file,<br/>import_match")]
    backups[("backups folder<br/>backups, last-backup-failed.txt,<br/>a restore's temporary files")]
    folder[("Folder of copies")]
    ui --> rest
    aitools --> mcp
    allow -->|"which folder, then try again now"| rest
    rest --> features
    mcp --> features
    features --> db
    rest --> chats
    rest --> copilot
    chats --> gptmedia
    gptmedia --> attach
    chats -->|"save each exchange"| features
    copilot -->|"save each request"| features
    rest --> attach
    attach --> db
    rest --> files
    rest --> copiesbox
    files --> service
    service --> attach
    service --> db
    files -->|"promptbackup-date-time.json.gz"| backups
    service -->|"temporary files"| backups
    files -.->|"BackupWritten event"| copiesbox
    copiesbox --> copier
    copier -->|"reads the newest backup"| backups
    copier -->|"writes and checks the copy"| folder
    copiesbox -->|"folder, state, records"| db
```

The app is one Spring Boot program. The UI, the REST API and the MCP server share the same feature code, organised by
feature (see [CLAUDE.md](../CLAUDE.md)). Everything lives in PostgreSQL, the images, video and audio too.

**Backups, of any size (since 1.26.0).** `BackupFiles` writes a gzip JSON export of everything to the backups folder
every night at 02:30 and on **Back up now**. It never deletes a backup by itself. `BackupService` writes the export as
it reads it, from one snapshot, each stored file 128 KB at a time, so no picture and no backup is ever whole in memory.
A restore reads the file twice (see [Restoring a backup](#restoring-a-backup)). The format is unchanged, so older
backups restore as before. Why: [ADR 0005](adr/0005-streamed-backups-and-restores.md).

**A failed backup.** `BackupFiles` keeps why the last backup failed (`memory`, `stopped`, `disk_full`, `database`,
`database_memory` or `failed`), with the time and plain words, in `last-backup-failed.txt` in the backups folder, until
a backup is written again. **Backup & restore** shows it above the list of backups. When the app starts, a backup left
half written (`promptbackup-*.json.gz.tmp`) is said as "stopped while writing it", and what a cut-off restore left is
deleted.

**Out of memory.** The app answers "PromptBackup ran out of memory" (REST: 503 `Out of memory`; MCP tools the same
sentence) when an `OutOfMemoryError` is anywhere in the causes, never "the database is not reachable". The service runs
with `-XX:+ExitOnOutOfMemoryError`, so the JVM ends and is started again (see [Deployment](#deployment)).
PostgreSQL running out of memory (SQLSTATE 53200) is answered "PromptBackup's database ran out of memory" (503 `Database
out of memory`), never "not reachable". `RestartLoop` writes each start and normal stop to `promptbackup-starts.txt` in
the backups folder: after 3 starts in a row that ended without a normal stop, each within 10 minutes of the next, it
leaves the background jobs that read every chat (code library, keys and passwords, checklists, automatic tags) paused
until a start after a normal stop, and the page says so (`GET /api/background`).

**Stored files.** `GET /api/attachments/{id}` sends a picture or video as it reads it from the database, 128 KB
at a time (`StoredFile`); a range request reads only its part.

**Imports.** `ChatImportService` reads ChatGPT and Claude downloads and Claude Code sessions. Since 1.26.0 it keeps the
pictures and voice clips of a ChatGPT download (`ChatGptFiles` finds them in the .zip, `ChatGptMedia` checks and
stores them; [ADR 0003](adr/0003-chatgpt-download-pictures.md)). `CopilotImportService` imports the Copilot chats VS
Code keeps ([ADR 0001](adr/0001-vscode-copilot-chat-import.md)). Both save through `PromptService`, like a backup from
an AI tool. An AI tool's import counts only that tool's own chats as already there: `copilot-…` and `mcp` for Copilot,
`claude-code-…` for Claude Code, so the two never take each other's chats.

**The second copy (since 1.26.0).** `BackupCopies` copies each new backup to a folder the person chooses in
**Backup & restore › Also keep a copy in…**:

- After each backup, `BackupFiles` publishes a `BackupWritten` event with the backup's size and SHA-256, worked out
  while it was written. `BackupCopies` hands the copy to its own single thread, `backup-copies`, and returns at once.
  A drive that hangs or is gone never holds up a backup.
- `BackupCopier` writes the copy under a temporary name, flushes it to the disk, reads it back and compares size and
  SHA-256 with the backup's. Only then does it rename the file to the backup's name. That is what "checked" means on
  the page. It never replaces a file: when a different file has the name (another PC's backup in a synced folder), the
  copy takes the next free number.
- When the folder can't be used, the copy waits. A background check runs every 5 minutes. It copies the newest backup
  once the drive is back or the folder is allowed. Each backup holds everything, so the newest is enough. After copies
  that failed, or tries that found the folder not allowed or never usable, it waits twice as long each time, at most 6
  hours. A new backup is still tried at once.
- **Back up now** waits at most 20 seconds for the copy. If the copy takes longer, the toast says it is still being
  made, and the line in Backup & restore asks again every 3 seconds while the dialog is open.
- The page says why a copy waits: the drive isn't plugged in, the folder isn't there, PromptBackup may not write there
  (with what to do), the folder can never be used (with why), or the reason a copy failed. After 7 days without a copy
  while a backup waits, it starts with "No copy for N days".
- Nothing in the folder is deleted unless **Keep only the newest N copies** is ticked. Then only older copies this PC
  made, and only while each still has the size and SHA-256 written down when it was made. Other PCs' backups and every
  other file stay.
- Refused folders: a network drive or folder, Google Drive's own `G:` drive (it exists only for the person signed in;
  the page says to use Mirror files and a folder inside My Drive), a folder with a symbolic link on the way (it could
  lead to another computer; it is never followed), the backups folder, a folder in it or one that holds it, and a
  folder in PromptBackup's own data folder.

**The allow step (Windows).** The app's service runs as LocalService, which can't write to a person's own folders,
such as a folder OneDrive syncs. The Start-menu item **PromptBackup - Allow backup copies** gives the service's own
SID, `NT SERVICE\PromptBackup`, Modify on that one folder. See [the allow step](#allow-the-folder-of-copies) below and
[ADR 0002](adr/0002-backup-copies-setting-and-allow-step.md) for why.

## Key flows

### Saving a chat

```mermaid
sequenceDiagram
    autonumber
    participant T as AI tool
    participant M as MCP server
    participant P as PromptService
    participant D as PostgreSQL
    T->>M: backup_prompt(workspace, prompt, response, model, source)
    M->>P: backup, with the source the tool named, else mcp
    P->>D: find the workspace or make it
    P->>D: save the exchange byte for byte, unless the same one is there
    P-->>M: saved as a number, or already backed up
    M-->>T: Backed up as N in workspace W
```

The main journey. The AI tool's instructions ask it to call `backup_prompt` after every answer. An identical exchange
is not saved twice. Tags, code blocks, keys and passwords, and to-do lists are read from the text in the same step;
background jobs do older and restored chats. Since 1.26.0 Copilot's instructions ask for the source `copilot-mcp`, so
the VS Code import knows Copilot's own chats.

### A backup and its second copy

```mermaid
sequenceDiagram
    autonumber
    participant T as Nightly 02:30 or Back up now
    participant F as BackupFiles
    participant S as BackupService
    participant D as PostgreSQL
    participant B as Backups folder
    participant C as BackupCopies
    participant W as backup-copies thread
    participant P as BackupCopier
    participant X as Folder of copies
    T->>F: run
    F->>S: write the export into promptbackup-(time).json.gz.tmp
    S->>D: one snapshot, each stored file read 128 KB at a time
    S->>B: gzip JSON, written as it is read
    alt writing fails
        F->>B: delete the .tmp, write last-backup-failed.txt
        F-->>T: failed: the page says why until a backup is written
    else written
        F->>B: rename it to promptbackup-(time).json.gz
        F-)C: BackupWritten(name, size, SHA-256)
        C->>W: copy the newest backup, if a folder was chosen
        Note over T,C: The backup is done here. A slow or missing drive never holds it up.
        W->>X: is the drive there, is the folder there, may PromptBackup write there
        alt the folder can't be used now
            W->>D: note why (unplugged, missing, denied, unusable or failed)
            Note over W: the check every 5 minutes tries again
        else the newest backup isn't copied yet
            W->>D: record the temporary file
            W->>P: copy
            P->>X: write promptbackup-copy-(random).tmp and flush it
            P->>X: read it back, compare size and SHA-256 with the backup's
            P->>X: rename it to the backup's name, or the next free number
            W->>D: record the copy (name, size, SHA-256) and when
            opt Keep only the newest N copies
                W->>X: delete older copies this PC made that still match their record
            end
        end
        T->>C: Back up now only: how did the copy go
        C-->>T: the outcome within 20 s, else copying
    end
```

The backup is written as it is read, so its size doesn't depend on memory; its size and SHA-256 come out of the same
pass. The event keeps the backup and its copy apart: `BackupFiles` doesn't know about copies, and a copy never makes a
backup fail. One thread does all copy work, so two copies never run at once. A temporary copy left by one that stopped
half way is recorded first and deleted before the next copy to that folder.

### Restoring a backup

```mermaid
sequenceDiagram
    autonumber
    participant R as Import, Restore or a copy's Restore
    participant F as BackupFiles
    participant S as BackupService
    participant B as Backups folder
    participant D as PostgreSQL
    opt Restore from a file (Import)
        R->>F: the upload
        F->>B: promptbackup-import-(random).tmp, written as it arrives
    end
    R->>S: restore the file
    S->>B: pass 1: everything but the attachments, skipped without unpacking
    S->>S: valid JSON, a PromptBackup export of a version it reads, gzip read to its end
    alt damaged or not an export
        S-->>R: 400, nothing restored
    else the file is sound
        S->>D: one transaction
        S->>B: pass 2: the attachments, one at a time
        loop each picture
            alt stored here already
                S->>B: read past it, not unpacked
            else new
                S->>B: unpack it into promptbackup-picture-(random).tmp, SHA-256 on the way, at most 1 GB
                S->>D: check it and send it from that file
            end
        end
        S->>D: one lock per workspace, then merge workspaces, notebooks, chats, notes and the rest
        S->>D: commit, or roll it all back if anything is wrong
        S-->>R: what was added and what was skipped
    end
    R->>B: delete the temporary files
```

Import, Restore in the backups folder and a copy's Restore all go through `BackupService.restore`. The file is never
read whole: memory doesn't grow with the pictures (about 50 MB stays in use with 1 GB of them). The cost is reading the
file twice and temporary files: the drive of the backups folder needs room for the backup being written, an upload or a
copy being restored and one picture, and 256 MB more for the database and Windows: `TempFiles` checks every file a
restore writes there, and `BackupFiles` every backup, when it is made and every 8 MB, and stops it (507, nothing written
or restored) before it would leave less. Anything wrong restores nothing. The pictures go first: they take the longest
and need no locks. The chats and notes are then written under one lock per workspace (`chats:<id>` in `AdvisoryLocks`)
and one `highlights` lock for all their highlights, not one per chat, so any number of chats is restored (PostgreSQL's
lock table holds about 13,000); a save into one of those workspaces, or a highlight added, waits until the restore
commits. A move, and an import filling pictures into a chat it saved before, read where their chats are again once those
workspaces are held, and hold the ones they are in now. Measured with `BackupHeapTest` and `BackupLocksApiTest`; see
[ADR 0005](adr/0005-streamed-backups-and-restores.md).

### Allow the folder of copies

```mermaid
sequenceDiagram
    autonumber
    actor U as Person
    participant A as allow-backup-copies.ps1
    participant P as PromptBackup app
    participant W as Windows UAC
    participant G as the same script, as administrator
    participant X as Folder of copies
    U->>A: Start menu, PromptBackup - Allow backup copies
    A->>P: GET /api/backup/copies on 127.0.0.1, no proxy
    P-->>A: the folder chosen in Backup and restore
    A->>X: check the folder and what is in it
    A->>U: Let PromptBackup write its backup copies to this folder?
    U-->>A: Yes
    A->>W: start itself again with -Grant, and a pipe for its reason
    W->>U: permission prompt
    U-->>W: Yes
    W->>G: run as administrator
    G->>X: check again, hold every folder on the way open
    G->>X: read the permissions of the folder and each file, each on its own handle
    G->>X: add the service SID's Modify entry, write each one back as it is
    G->>X: check again: what is in it, each as written, everyone else's access as before
    alt anything differs, or an error
        G->>X: put every permission back byte for byte, take the entry from anything new
        G-->>A: exit 1 or 2 and the reason, or 5 if it couldn't put them back
    else every check passes
        G-->>A: exit 0
        A->>P: POST /api/backup/copies/sync
        P-->>A: how the copy went
    end
    A->>U: message box: done, or why not and what to do
```

What the step does, in plain words:

- It asks the running app which folder was chosen. It works only with PromptBackup on this computer.
- It checks the folder. The folder must be on a drive of this PC (no network drive, no `subst` drive, not Google
  Drive's own drive), not a whole drive, with no link on the way and no invisible characters in its name. It may not
  be a folder Windows, programs or other accounts depend on: Windows, Program Files, ProgramData, the profiles folder,
  a whole user folder or known folder such as Documents or OneDrive, AppData, dot-folders, Public, Default, or a folder
  on the PATH.
- It checks what is in the folder: nothing, or only PromptBackup's own files (its backups, a copy being written, the
  write test) and File Explorer's `desktop.ini` and `Thumbs.db`, with no links, hard links or folders. A copy OneDrive
  keeps only online counts as PromptBackup's file. Anything else: the person makes a new folder for the copies.
- It asks the person, then starts itself again as administrator. Windows asks for permission (UAC).
- The administrator run checks everything again. It holds every folder from the drive root down open, so none can be
  renamed or swapped for a junction meanwhile, and compares the held folder's real path with the checked one.
- It adds one entry, `NT SERVICE\PromptBackup` with Modify, to the folder (for itself and what is made in it) and to
  each file in it (as passed on from the folder). It writes each permission block back as it is, on its own handle
  (`SetKernelObjectSecurity`). Unlike `icacls`, that doesn't make Windows work out again what the folder and its
  files inherit, so a folder moved there from elsewhere doesn't quietly take on its new parent's entries.
- It reads everything again: what is in the folder, each block exactly as written, and what everyone else may do
  (allowed or denied, on the folder and on what is made in it) compared with before. Any difference, anything that
  turned up meanwhile, or any error puts every block back byte for byte and checks it is.
- The undo also takes the entry away from anything made in the folder meanwhile. It knows the entry by its shape (the
  SID, allow, Modify, passed on as from the folder), not by Windows' "inherited" flag, and what was there before by
  its file ID. It says "the access was taken away again" only when that worked; otherwise it exits 5 and names where to
  remove `NT SERVICE\PromptBackup` by hand.
- Exit codes of the administrator run: 0 given, 1 not given (a check after writing failed), 2 refused, 3 a program is
  using the folder, 4 no PromptBackup service, 5 given and couldn't be taken away again. The reason comes back through
  a named pipe the first run opened (text only, at most 1000 characters).
- Once given, it asks the app to copy the newest backup now and says in a message box how that went. If Windows still
  says no, something else blocks it, such as Controlled folder access in Windows Security. A drive that keeps no
  permissions (FAT32, exFAT) needs nothing.

The uninstaller doesn't take the entry back: the folder and the copies stay the person's.

### Restore from the folder of copies

```mermaid
sequenceDiagram
    autonumber
    actor U as Person
    participant UI as Backup and restore
    participant C as BackupCopies
    participant D as PostgreSQL
    participant X as Folder of copies
    participant B as Backups folder
    UI->>C: GET /api/backup/copies/files
    C->>X: list the backups there, newest first
    C->>D: which of them this PC made
    C-->>UI: each with Made by: This PC, or Another PC or an earlier install
    U->>UI: Restore
    opt not made by this PC
        UI->>U: confirm: restore it only if you know where it came from
    end
    UI->>C: POST /api/backup/copies/files/NAME/restore
    C->>X: no network folder, no symbolic link on the way
    C->>B: copy it to promptbackup-restore-(random).tmp, SHA-256 on the way
    C->>D: same size and SHA-256 as recorded when this PC made it?
    alt not this PC's, and not confirmed
        C-->>UI: 409, the page asks, then sends it again with fromElsewhere
    else this PC's, or confirmed
        C->>D: restore it as in Restoring a backup: adds what is missing, deletes nothing
        C-->>UI: what was added
    end
```

This is how a new PC, or this PC after Windows was reinstalled, gets its chats back: install PromptBackup, choose the
same folder in **Also keep a copy in…**, and restore. Only this PC's records say which copies it made, and those
records are not in backups. So after a reinstall the older copies show as "Another PC or an earlier install". A
backup this PC didn't make is restored only after the person confirms: "This backup wasn't made by this PC: restore
it only if you know where it came from, such as your previous PC, or this PC before Windows was reinstalled." A file
anyone put in a shared folder is never merged unasked.

Every copy can be restored from here. For one this PC didn't make, its chats and notes (not its pictures) may take at
most a quarter of the app's memory once unpacked (at least 64 MB; 128 MB for the installed service); past that, the
message points to **Restore from a file › Import**. A copy OneDrive keeps only online can't be read by the service:
the message says to choose **Always keep on this device** first.

### Import from VS Code (GitHub Copilot)

```mermaid
sequenceDiagram
    autonumber
    actor U as Person
    participant UI as Backup and restore
    participant S as CopilotImportService
    participant P as PromptService
    participant D as PostgreSQL
    U->>UI: Keep the Copilot chats still on this PC
    UI->>U: the browser's folder window
    U-->>UI: the folder VS Code keeps them in, then Upload
    UI->>S: POST /api/import/copilot/folders: each storage folder's workspace.json
    S-->>UI: the workspace of each folder, and whether VS Code still shows it
    loop parts of at most 20 sessions or about 8 MB
        UI->>S: POST /api/import/copilot: a line that lists the files, then their bytes
        S->>S: each file to a temporary file, replayed, the copy VS Code shows picked
        S->>D: chats Copilot saved in each request's time, and earlier imports
        S->>P: each request not there yet, with its answer (source copilot-import)
        P->>D: save it, unless the same exchange is there
        S->>D: import_match: which Copilot chat stands for which request
        S-->>UI: added, already there, skipped, waiting, problems
    end
    UI-->>U: the summary, in a live region
```

VS Code keeps each Copilot chat session as a file under `%APPDATA%\Code\User`, in two formats (`.json`, `.jsonl`).
The service runs as LocalService and can't read that folder, so the page reads it, after the browser asks, and sends
the files in parts. The server parses them as they stream, keeping only the fields it uses. A chat Copilot saved
itself through MCP (`copilot-…`, or `mcp` from before its instructions named a source) stands for the request it
answered, one chat for one request; another AI tool's chat never does. Requests VS Code or an extension sent are
tagged `sent-by-vs-code`. A session file can be gigabytes, since only its chat is kept; a session whose requests and
answers hold more than 100 million characters (or one request and its answer more than 50 million) is reported as too
large. Not imported yet: chats VS Code 1.98 and older kept only in `state.vscdb`. Why it is split this way: [ADR 0001](adr/0001-vscode-copilot-chat-import.md).

### Import a ChatGPT download with its pictures

```mermaid
sequenceDiagram
    autonumber
    actor U as Person
    participant UI as Backup and restore
    participant I as ChatImportService
    participant F as ChatGptFiles
    participant M as ChatGptMedia
    participant A as AttachmentService
    participant P as PromptService
    participant D as PostgreSQL
    U->>UI: Import from ChatGPT or Claude: the .zip
    UI->>I: POST /api/import/chats
    I->>I: copy the upload to a temporary file
    I->>F: index the .zip: walk its names twice, read the two picture lists
    Note over F: refused past 100,000 entries or 16 million characters of names
    loop each exchange of each conversation
        I->>M: keep the files its messages point at
        M->>F: find each by its id
        M->>M: read it alone, within the limits, check its bytes, SHA-256
        M->>A: store it once
        A->>D: stored file, sent from its bytes
        alt saved from parts and waiting for these, or still as before pictures were kept
            I->>P: fill the pictures in, nothing else changes
            P->>D: update that chat's question and answer
        else held already
            Note over I: nothing to do
        else new
            I->>P: save it with each picture where its message showed it
            P->>D: save it
        end
    end
    I-->>UI: chats added and already there, pictures kept, missing, filled in, left out
    UI-->>U: the summary, and Show the chats with missing pictures
```

A picture goes into the chat's text as a stored file (`![words](/api/attachments/<sha256>/<name>)`), as the Chrome
extension does, so search, Space used, backups and the nightly clean-up need nothing new. Files are found only by the
id a message points at; the type comes from the bytes. Limits per file (`promptstore.attachments.max-bytes`, 100 MB),
per import (about twice the upload, `PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES`, `PROMPTSTORE_IMPORT_MAX_MEDIA_FILES`) and
per chat (2,000 pictures ChatGPT made) keep a crafted .zip cheap. Snippets show a picture as its words in brackets.
Tagging version 2 skips the pictures' links, so the background job tags every chat and note again once after the
update. Details: [ADR 0003](adr/0003-chatgpt-download-pictures.md).

### The prompt library

```mermaid
flowchart LR
    ui["Web UI<br/>Prompt library page"] -->|"/api/templates, star, used"| svc["TemplateService"]
    tool["AI tool<br/>slash command"] -->|"MCP prompts/get"| prompts["mcp/TemplatePrompts"]
    prompts --> svc
    svc --> db[("prompt_template")]
    svc -->|"TemplatesChanged"| prompts
    backup["BackupService<br/>export and restore"] --> db
```

One row of `prompt_template` is one prompt of the library (since 1.27.0; the code, the table and the REST paths keep the
older word "template") for the page, the REST API, MCP and backups. The page loads all of them (at most 200) and searches, filters and sorts them in the browser, so the
server has no library search. A use is counted by one update on the server, from **Copy** and **Use** in the page
(`POST /api/templates/{id}/used`) and from each `prompts/get`, so slash commands run in AI tools count too; it does not
change `updated_at`, and a count that fails never stops the copy or the command. A restore is lenient where the API is
strict: each prompt is restored in a savepoint, and one the library can't take is counted and left out instead of
failing the restore. Why: [ADR 0004](adr/0004-prompt-library.md).

Prompts also come and go as files (PBACKUP-28): `POST /api/templates/import/preview` and `/import` read a CSV or JSON
file from the request body (`TemplateFiles`, at most 5 MB), `GET /api/templates/export` writes one, and
`/export/check` first names the prompts holding something like a key. Why: [ADR 0006](adr/0006-prompt-files-and-insert.md).

## Data: what 1.26.0 adds

`V43__backup_copies.sql` and `V44__import_match.sql` only add tables. The copy tables belong to this PC: backups don't
carry them, a restore never brings another PC's folder, and updates keep them like every table.

| Table or file | What it holds |
|---------------|---------------|
| `backup_copies` | One row, or none when no folder is chosen. `folder`, `chosen_at`, `keep_newest` (1 to 1000, null keeps all), the last copy (`copied_name` here, `copied_as` there, `copied_at`), and the last try: `problem` (`unplugged`, `missing`, `denied`, `unusable`, `failed` or null), `problem_detail`, `tried_at`, `failures` (tries in a row that failed or found the folder not allowed or unusable, for the longer waits). |
| `backup_copy_file` | Each file this PC wrote to a folder of copies: `folder`, `name`, `size`, `sha256`, `made_at`, and `temporary` for a copy under way. "Keep only the newest N" deletes only these, and only while size and SHA-256 still match. The list marks these as made by this PC. |
| `import_match` | Which imported request a chat an AI tool saved stands for: `prompt_id` (the chat, never changed), `source` (the import), `conversation_id` (the session), `matched_at`. It keeps one Copilot chat from standing for two requests across parts and imports. It goes away with the chat and doesn't travel with backups. |
| `last-backup-failed.txt` | A file in the backups folder, not a table: the time, reason and plain words of the last failed backup. Deleted when a backup is written. |

**Stop copying** deletes the `backup_copies` row only. The records stay, so the copies are still known as this PC's if
the folder is chosen again.

## Data: what 1.27.0 adds

`V45__prompt_library.sql` only adds columns, each with a default, to `prompt_template`. Prompts saved before 1.27.0 join
the library unchanged.

| Column | What it holds |
|--------|---------------|
| `description` | Up to 500 characters; empty when there is none. |
| `tags` | Up to 10 tags of up to 40 characters, as typed, one of each whatever its case. |
| `starred_at` | When it was starred; null when it isn't. |
| `use_count`, `last_used_at` | How often it was used on this PC, and when last. |

Backups (format version 2, as before) carry these five with each prompt.

## Data: what 1.28.0 adds

`V46__import_parts.sql` in the desktop's folder (`db/edition/desktop`; the cloud runs the same change as V48,
[ADR 0009](adr/0009-migrations-per-edition.md)) adds one column to `prompt_entry`, null for every chat there is.

| Column | What it holds |
|--------|---------------|
| `import_parts` | For a ChatGPT chat saved from parts of a split download: the Markdown it shows each picture and voice clip with, and the ids of those it waits for. The bin keeps it with a deleted chat; backups don't carry it, so a restored chat is at worst added again. |

## Data: what Sync to cloud adds

`V47__sync.sql` and `V48__sync_sign_in.sql` in the desktop's folder (`db/edition/desktop`; the cloud runs the same
changes as V45 and V46, [ADR 0009](adr/0009-migrations-per-edition.md)) give every chat and note a `sync_id` and add
two tables. They rewrite the chats and notes once, so an update needs free disk space about the size of them.

| Table or column | What it holds |
|-----------------|---------------|
| `prompt_entry.sync_id`, `note.sync_id` | An id that means the same on this computer and in the cloud. |
| `sync_setting` | One row, or none: off until the person signs in (or pastes a token) and turns it on. The cloud's address, this computer's token, whose it is, and how the last run went. |
| `sync_sent` | A fingerprint of each chat and note as last sent, so new, edited and deleted ones are found by comparing. With it (`V52`) the secret detector that blanked it and a hash of what was sent: after a detector change every one is blanked again here, and only those that now differ are sent. `blanked` (`V53`) does the same when more was blanked out: how many values `secret_blanked` held when the row was masked. |
| `secret_blanked` | `V53`, shared by both editions, used only on the computer: the SHA-256 and length of each key or password blanked out, never the value, for those of 8 characters or more that do not read like a word or a name in code (`secret_finding.copies_masked`, `V54`, says of each value found whether it is one, for the question before blanking out). Sync masks every exact copy of one in what it sends; backups carry it, and a restore adds up to 10,000 rows of 200 lengths ([ADR 0014](adr/0014-masking-copies-of-blanked-out-values.md)). |
| `prompt_entry.sync_made`, `note.sync_made` | `V51`, shared by both editions: true in the cloud for what sync created there, false for what was saved straight into it (and always on the computer). **Remove the cloud copy** deletes what is true, whichever computer sent it ([ADR 0013](adr/0013-removing-the-cloud-copy.md)). |

Backups don't carry `sync_id`, `sync_setting` or `sync_sent`, so what is restored gets new ids. Syncing to the same
account after a restore on a new computer, a chat the cloud already has is not added again, but a later edit of it adds a
second one, and notes are added a second time.

## Deployment

Releasing, rolling back and watching the setup, the website and the cloud app: [delivery](delivery.md) and
[monitoring](monitoring.md).

```mermaid
flowchart TB
    subgraph pc["Windows PC"]
        startmenu["Start menu: PromptBackup,<br/>Connect AI tools,<br/>Allow backup copies"]
        subgraph services["Windows services (LocalService)"]
            appsvc["PromptBackup<br/>own SID: NT SERVICE\PromptBackup<br/>127.0.0.1:18080<br/>restarted after 10 s, 30 s, 60 s"]
            dbsvc["PromptBackupDB<br/>127.0.0.1:18432"]
        end
        subgraph prog["Program folder"]
            host["service\PromptBackup.exe<br/>service host"]
            war["jre and prompt-store.war<br/>-Xmx512m -XX:+ExitOnOutOfMemoryError"]
            pgsql["pgsql: PostgreSQL 17"]
            scripts["scripts\allow-backup-copies.ps1<br/>and the setup's scripts"]
        end
        subgraph data["Data folder"]
            pgdata[("pgdata")]
            bk[("backups")]
            other["logs, .env, secrets"]
        end
        copyfolder[("Folder of copies<br/>NT SERVICE\PromptBackup: Modify")]
    end
    appsvc --> host
    host --> war
    dbsvc --> pgsql
    pgsql --> pgdata
    war -->|"JDBC"| dbsvc
    war -->|"each backup"| bk
    war -->|"a checked copy"| copyfolder
    startmenu -->|"Allow backup copies"| scripts
    scripts -->|"UAC, then one entry per handle"| copyfolder
```

The Windows setup installs two services that start with Windows. The database service starts PostgreSQL through
`pg_ctl`. The app service starts the app through PromptBackup's own service host. Both run as
`NT AUTHORITY\LocalService`. The program folder is `C:\Program Files\PromptBackup` by default. The data folder, with
the database, the backups, the logs and the settings, is `%ProgramData%\PromptBackup`, and updates keep it.
`installer/scripts/setup-services.ps1` sets this up on every install and update; see
[installer/README.md](../installer/README.md).

**Memory and restarts.** Java runs with `-Xms64m -Xmx512m -XX:+ExitOnOutOfMemoryError`. When the app runs out of
memory the JVM ends at once (exit code 3) instead of running on half broken. The service host writes "The app stopped
on its own (exit code 3)" to `logs\PromptBackup.wrapper.log` and stops with an error, and Windows' failure actions
start the service again after 10 s, 30 s, then 60 s, counting afresh after an hour (`sc.exe failure` with
`sc.exe failureflag 1`). The Docker image has the same flag, and its Compose file restarts it (`unless-stopped`).

Two things the setup does on every install and update, since 1.26.0:

- **The service's own SID.** `sc.exe sidtype PromptBackup unrestricted` puts the SID `NT SERVICE\PromptBackup` in the
  service's token, so the allow step can grant that SID alone instead of every LocalService service. It takes effect
  when the service starts; the setup sets it before it starts the service. The service still runs as LocalService,
  and the data folder's permissions don't change. The SID is made from the service's name, so it stays the same across
  updates and reinstalls, and a folder allowed once stays allowed.
- **The program folder's permissions.** The setup sets them wherever the program is installed. It refuses a program
  folder with a link in it, makes Administrators the owner of all of it, replaces the folder's own entries
  (Administrators and SYSTEM full control; Users, LocalService and app packages read and run; nothing inherited from
  the folder above), resets everything under it to take only those, and reads them back. `C:\Program Files` gives this
  anyway. A program folder chosen elsewhere, such as `C:\PromptBackup`, would otherwise let every user change the
  programs the services run. Nothing writes to the program folder while PromptBackup runs.

### Checks after an update (Windows)

Run these in PowerShell. In PowerShell `sc` means `Set-Content`, so type `sc.exe`.

```powershell
sc.exe qsidtype PromptBackup                 # SERVICE_SID_TYPE:  UNRESTRICTED
sc.exe qfailure PromptBackup                 # RESET_PERIOD 3600; three RESTART actions: 10000, 30000, 60000 ms
Select-String -Path "C:\Program Files\PromptBackup\service\PromptBackup.xml" -Pattern 'ExitOnOutOfMemoryError'
icacls "C:\Program Files\PromptBackup"       # Administrators and SYSTEM (F); Users, LOCAL SERVICE and app packages (RX)
icacls "E:\PromptBackup"                     # the folder of copies: NT SERVICE\PromptBackup:(OI)(CI)(M)
```

- If the SID type is not `UNRESTRICTED`, run the same setup again. As administrator,
  `sc.exe sidtype PromptBackup unrestricted` and then `Restart-Service PromptBackup` do the same. Until then the copies
  to a folder that was allowed say that PromptBackup may not write there.
- If the folder of copies has no `NT SERVICE\PromptBackup` line, open **PromptBackup - Allow backup copies** from the
  Start menu again. (`icacls` only reads here; the allow step doesn't use it.)
- How backups went: the line above the backups in **Backup & restore** while one has failed, and
  `%ProgramData%\PromptBackup\backups\last-backup-failed.txt`. Running out of memory shows in
  `logs\PromptBackup.wrapper.log` ("The app stopped on its own (exit code 3)") and in the app's log.
- How copies went: the line under **Also keep a copy in…** in Backup & restore, and the app's log
  `%ProgramData%\PromptBackup\logs\PromptBackup.out.log`: "Backup copied to …" for each checked copy, and "The newest
  backup can't be copied to … yet (…): it is tried again later" once for each new problem.
- Re-tagging after the update: "Added automatic tags to N prompts and M notes" in the app's log until it is done.

### Other places it runs

| Where | How | The second copy there |
|-------|-----|-----------------------|
| From source, any OS | `./mvnw spring-boot:run`, PostgreSQL in Docker ([running](running.md#run-from-source-spring-boot)) | Works where the person running it may write; no allow step |
| Docker image | [docker/](../docker/README.md): the app in a container, backups in the `/data/backups` volume; heap at most 75% of the container's memory, `-XX:+ExitOnOutOfMemoryError`, restarted by Docker | The folder must be a mounted volume, or the copies stay inside the container |
| Kubernetes | [k8s/kubernetes.yaml](../k8s/kubernetes.yaml): PostgreSQL and the app, each with a volume (the app's memory limit is 1 GiB) | As for Docker |
| promptbackups.com | [website/](../website/README.md): Firebase Hosting, Authentication, Firestore, Cloud Storage and the Cloud Function `api`; it serves the Copilot copy of the instructions as `copilot-instructions.md` | Not part of the app: it hands out the setup |

On Linux and macOS the page's "may not write there" line says to give the account PromptBackup runs as permission to
write to the folder.
