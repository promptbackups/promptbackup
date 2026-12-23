# Architecture

How PromptBackup is put together, drawn from the code as it is. Each diagram has a few sentences on what it shows
and why it is built that way. Decisions that shape the code have their own records in [adr/](adr/).

- [Context](#context): the product, the people and programs around it
- [Building blocks](#building-blocks): what runs inside the app and where it keeps things
- [Key flows](#key-flows): saving a chat, a backup and its second copy, the allow step, restoring a copy
- [Data: the copy tables](#data-the-copy-tables)
- [Deployment](#deployment): where each part runs, and checks after an update

## Context

```mermaid
flowchart LR
    person(["Person who chats with AI tools"])
    subgraph pc["The person's computer"]
        app["PromptBackup<br/>app and its own database"]
        tools["AI tools<br/>Claude Code, GitHub Copilot,<br/>Claude Desktop and others"]
        ext["PromptBackup<br/>Chrome extension"]
        copies[("Folder of copies<br/>another drive, a USB drive<br/>or a synced folder")]
        syncapp["Sync app<br/>OneDrive, Google Drive"]
    end
    site["promptbackups.com<br/>download site"]
    aisvc["AI services<br/>run by other companies"]
    cloud["The sync app's cloud"]
    person -->|"browser, localhost:18080"| app
    tools -->|"MCP: backup_prompt, search, read"| app
    ext -->|"Save note, to localhost only"| app
    app -->|"a checked copy of each backup"| copies
    syncapp -.->|"watches the folder"| copies
    syncapp -.->|"uploads, under its own policy"| cloud
    tools -.->|"the conversation, under their own policy"| aisvc
    person -->|"downloads the setup"| site
```

PromptBackup runs on the person's own computer and talks only to programs on that computer: the browser, AI tools
over MCP and the Chrome extension. It has no accounts and connects to the internet only when its user turns on Sync to cloud
([the promises](legal/README.md)). Dotted lines are traffic PromptBackup does not make. AI tools send conversations
to their own services. If the person picks a synced folder for the second copy of the backups, the sync app uploads
those copies. PromptBackup only writes the file. The [privacy policy](legal/privacy-policy.md) says so under "The
PromptBackup app".

## Building blocks

```mermaid
flowchart TB
    subgraph clients["Programs on this PC"]
        ui["Web UI<br/>static/app.js"]
        aitools["AI tools"]
        allow["Start menu item<br/>Allow backup copies<br/>allow-backup-copies.ps1"]
    end
    subgraph app["PromptBackup app (Spring Boot)"]
        rest["REST API /api"]
        mcp["MCP server /mcp and /sse"]
        features["Features: prompt, note, search,<br/>tagging, code, secret, trash and more"]
        subgraph backup["backup package"]
            files["BackupFiles<br/>nightly at 02:30 and Back up now"]
            service["BackupService<br/>export, merge restore"]
            copiesbox["BackupCopies<br/>own thread: backup-copies<br/>check every 5 minutes"]
            copier["BackupCopier<br/>write, read back, rename"]
        end
    end
    db[("PostgreSQL 17<br/>chats, notes, files,<br/>backup_copies, backup_copy_file")]
    backups[("backups folder")]
    folder[("Folder of copies")]
    ui --> rest
    aitools --> mcp
    allow -->|"which folder, then try again now"| rest
    rest --> features
    mcp --> features
    features --> db
    rest --> files
    rest --> copiesbox
    files --> service
    service --> db
    files -->|"promptbackup-date-time.json.gz"| backups
    files -.->|"BackupWritten event"| copiesbox
    copiesbox --> copier
    copier -->|"reads the newest backup"| backups
    copier -->|"writes and checks the copy"| folder
    copiesbox -->|"folder, state, records"| db
```

The app is one Spring Boot program. The UI, the REST API and the MCP server share the same feature code, organised by
feature (see [CLAUDE.md](../CLAUDE.md)). Everything lives in PostgreSQL, the images, video and audio too.

**Backups.** `BackupFiles` writes a gzip JSON export of everything to the backups folder every night at 02:30 and on
**Back up now**. It never deletes a backup by itself.

**The second copy (since 1.26.0).** `BackupCopies` copies each new backup to a folder the person chooses in
**Backup & restore › Also keep a copy in…**:

- After each backup, `BackupFiles` publishes a `BackupWritten` event. `BackupCopies` hands the copy to its own
  single thread, `backup-copies`, and returns at once. A drive that hangs or is gone never holds up a backup.
- `BackupCopier` writes the copy under a temporary name, flushes it to the disk, reads it back and compares size and
  SHA-256 with the backup. Only then does it rename the file to the backup's name. That is what "checked" means on the
  page. It never replaces a file: when a different file has the name (another PC's backup in a synced folder), the
  copy takes the next free number.
- When the folder can't be used, the copy waits. A background check runs every 5 minutes. It copies the newest backup
  once the drive is back or the folder is allowed. Each backup holds everything, so the newest is enough. When copies
  fail in a row for any other reason, it waits twice as long after each one, at most 6 hours. A new backup is still
  tried at once.
- **Back up now** waits at most 20 seconds for the copy. If the copy takes longer, the toast says it is still being
  made, and the line in Backup & restore asks again every 3 seconds while the dialog is open.
- The page says why a copy waits: the drive isn't plugged in, the folder isn't there, PromptBackup may not write there
  (with what to do), or the reason a copy failed. After 7 days without a copy while a backup waits, it starts with
  "No copy for N days".
- Nothing in the folder is deleted unless **Keep only the newest N copies** is ticked. Then only older copies this PC
  made, and only while each still has the size and SHA-256 written down when it was made. Other PCs' backups and every
  other file stay.
- The folder may not be on a network drive, and it may not be the backups folder, a folder in it, or a folder that
  holds it.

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
    T->>M: backup_prompt(workspace, prompt, response, model)
    M->>P: backup, source mcp
    P->>D: find the workspace or make it
    P->>D: save the exchange byte for byte, unless the same one is there
    P-->>M: saved as a number, or already backed up
    M-->>T: Backed up as N in workspace W
```

The main journey. The AI tool's instructions ask it to call `backup_prompt` after every answer. An identical exchange
is not saved twice. Tags, code blocks, keys and passwords, and to-do lists are read from the text in the same step;
background jobs do older and restored chats.

### A backup and its second copy

```mermaid
sequenceDiagram
    autonumber
    participant T as Nightly 02:30 or Back up now
    participant F as BackupFiles
    participant C as BackupCopies
    participant W as backup-copies thread
    participant P as BackupCopier
    participant D as PostgreSQL
    participant X as Folder of copies
    T->>F: run
    F->>F: export everything to a temp file, then rename it
    F-)C: BackupWritten(name)
    C->>W: copy the newest backup, if a folder was chosen
    Note over T,C: The backup is done here. A slow or missing drive never holds it up.
    W->>X: is the drive there, is the folder there, may PromptBackup write there
    alt the folder can't be used now
        W->>D: note why (unplugged, missing, denied or failed)
        Note over W: the check every 5 minutes tries again
    else the newest backup isn't copied yet
        W->>D: record the temporary file
        W->>P: copy
        P->>X: write promptbackup-copy-(random).tmp and flush it
        P->>X: read it back, compare size and SHA-256
        P->>X: rename it to the backup's name, or the next free number
        W->>D: record the copy (name, size, SHA-256) and when
        opt Keep only the newest N copies
            W->>X: delete older copies this PC made that still match their record
        end
    end
    T->>C: Back up now only: how did the copy go
    C-->>T: the outcome within 20 s, else copying
```

The event keeps the backup and its copy apart: `BackupFiles` doesn't know about copies, and a copy never makes a
backup fail. One thread does all copy work, so two copies never run at once. A temporary file left by a copy that
stopped half way (the service stopped, a drive pulled out) is recorded first and deleted before the next copy to that
folder.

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
    A->>W: start itself again with -Grant
    W->>U: permission prompt
    U-->>W: Yes
    W->>G: run as administrator
    G->>X: check again and hold every folder on the way open
    G->>X: icacls folder /grant *SID:(OI)(CI)M /L
    G->>X: check again, anything new takes the access away
    G-->>A: exit code 0 given, 1 icacls failed, 2 refused, 3 busy, 4 no service
    A->>P: POST /api/backup/copies/sync
    P-->>A: how the copy went
    A->>U: message box, Done and how the copy went
```

What the step does, in plain words:

- It asks the running app which folder was chosen. It works only with PromptBackup on this computer.
- It checks the folder. The folder must be on a drive of this PC (no network drive, no `subst` drive), not a whole
  drive, with no link on the way and no invisible characters in its name. It may not be a folder Windows, programs or
  other accounts depend on: Windows, Program Files, ProgramData, the profiles folder, a whole user folder or known
  folder such as Documents or OneDrive, AppData, dot-folders, Public, Default, or a folder on the PATH.
- It checks what is in the folder. Only nothing, or PromptBackup's own files (its backups, a copy being written, the
  write test), with no links, hard links or folders. A `desktop.ini` that File Explorer adds counts too: the person
  makes a new folder for the copies.
- It asks the person, then starts itself again as administrator. Windows asks for permission (UAC).
- The administrator run checks everything again. It holds every folder from the drive root down open, so none can be
  renamed or swapped for a junction meanwhile, and compares the held folder's real path with the checked one.
- It runs `icacls "<folder>" /grant *<SID of NT SERVICE\PromptBackup>:(OI)(CI)M /L`: Modify on that folder and what
  is in it, for the app's service alone. Other services that run as LocalService get nothing. Nothing else changes.
- It checks again after icacls. Anything that turned up meanwhile takes the access away again.
- It asks the app to copy the newest backup now and says in a message box how that went. If Windows still says no,
  something else blocks it, such as Controlled folder access in Windows Security.

The uninstaller doesn't take the grant back: the folder and the copies stay the person's.

### Restore from the folder of copies

```mermaid
sequenceDiagram
    autonumber
    actor U as Person
    participant UI as Backup and restore
    participant C as BackupCopies
    participant D as PostgreSQL
    participant X as Folder of copies
    UI->>C: GET /api/backup/copies/files
    C->>X: list the backups there, newest first
    C->>D: which of them this PC made
    C-->>UI: each with Made by: This PC, or Another PC or an earlier install
    U->>UI: Restore
    opt not made by this PC
        UI->>U: confirm: restore it only if you know where it came from
    end
    UI->>C: POST /api/backup/copies/files/NAME/restore
    C->>X: read the file
    C->>D: same size and SHA-256 as recorded when this PC made it?
    alt not this PC's, and not confirmed
        C-->>UI: 409, the page asks, then sends it again with fromElsewhere
    else this PC's, or confirmed
        C->>D: merge restore: adds what is missing, deletes nothing
        C-->>UI: what was added
    end
```

This is how a new PC, or this PC after Windows was reinstalled, gets its chats back: install PromptBackup, choose the
same folder in **Also keep a copy in…**, and restore. Only this PC's records say which copies it made, and those
records are not in backups. So after a reinstall the older copies show as "Another PC or an earlier install". A
backup this PC didn't make is restored only after the person confirms: "This backup wasn't made by this PC: restore
it only if you know where it came from, such as your previous PC, or this PC before Windows was reinstalled." A file
anyone put in a shared folder is never merged unasked.

Copies this PC made restore at any size. A backup from elsewhere that is too big to restore from the folder is
refused, and the message points to **Restore from a file › Import**.

## Data: the copy tables

Both tables come from `V43__backup_copies.sql`. They belong to this PC: backups don't carry them, a restore never
brings another PC's folder, and updates keep them like every table.

| Table | What it holds |
|-------|---------------|
| `backup_copies` | One row, or none when no folder is chosen. `folder`, `chosen_at`, `keep_newest` (1 to 1000, null keeps all), the last copy (`copied_name` here, `copied_as` there, `copied_at`), and the last try: `problem` (`unplugged`, `missing`, `denied`, `failed` or null), `problem_detail`, `tried_at`, `failures` (failed tries in a row, for the longer waits). |
| `backup_copy_file` | Each file this PC wrote to a folder of copies: `folder`, `name`, `size`, `sha256`, `made_at`, and `temporary` for a copy under way. "Keep only the newest N" deletes only these, and only while size and SHA-256 still match. The list marks these as made by this PC. |

**Stop copying** deletes the `backup_copies` row only. The records stay, so the copies are still known as this PC's if
the folder is chosen again.

## Deployment

```mermaid
flowchart TB
    subgraph pc["Windows PC"]
        startmenu["Start menu: PromptBackup,<br/>Connect AI tools,<br/>Allow backup copies"]
        subgraph services["Windows services (LocalService)"]
            appsvc["PromptBackup<br/>own SID: NT SERVICE\PromptBackup<br/>127.0.0.1:18080"]
            dbsvc["PromptBackupDB<br/>127.0.0.1:18432"]
        end
        subgraph prog["Program folder"]
            host["service\PromptBackup.exe<br/>service host"]
            war["jre and prompt-store.war"]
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
    scripts -->|"UAC, then icacls"| copyfolder
```

The Windows setup installs two services that start with Windows. The database service starts PostgreSQL through
`pg_ctl`. The app service starts the app through PromptBackup's own service host, and Windows restarts it after a
failure. Both run as `NT AUTHORITY\LocalService`. The program folder is `C:\Program Files\PromptBackup` by default.
The data folder, with the database, the backups, the logs and the settings, is `%ProgramData%\PromptBackup`, and
updates keep it. `installer/scripts/setup-services.ps1` sets this up on every install and update; see
[installer/README.md](../installer/README.md).

Two things the setup does on every install and update, since 1.26.0:

- **The service's own SID.** `sc.exe sidtype PromptBackup unrestricted` puts the SID `NT SERVICE\PromptBackup` in the
  service's token, so the allow step can grant that SID alone instead of every LocalService service. It takes effect
  when the service starts; the setup sets it before it starts the service. The service still runs as LocalService,
  and the data folder's permissions don't change. The SID is made from the service's name, so it stays the same across
  updates and reinstalls, and a folder allowed once stays allowed.
- **The program folder's permissions.** The setup sets them wherever the program is installed: Administrators and
  SYSTEM full control, Users and LocalService read and run, nothing inherited from the folder above
  (`icacls <program folder> /inheritance:r /grant:r ...`), then resets every file under it to inherit just that
  (`icacls <program folder>\* /reset /T /C /Q`). `C:\Program Files` gives this anyway. A program folder chosen
  elsewhere, such as `C:\PromptBackup`, would otherwise let every user change the programs the services run. Nothing
  writes to the program folder while PromptBackup runs.

### Checks after an update (Windows)

Run these in PowerShell. In PowerShell `sc` means `Set-Content`, so type `sc.exe`.

```powershell
sc.exe qsidtype PromptBackup                 # SERVICE_SID_TYPE:  UNRESTRICTED
icacls "C:\Program Files\PromptBackup"       # Administrators and SYSTEM (F), Users and LOCAL SERVICE (RX), nothing else
icacls "E:\PromptBackup"                     # the folder of copies: NT SERVICE\PromptBackup:(OI)(CI)(M)
```

- If the SID type is not `UNRESTRICTED`, run the same setup again. As administrator,
  `sc.exe sidtype PromptBackup unrestricted` and then `Restart-Service PromptBackup` do the same. Until then the copies
  to a folder that was allowed say that PromptBackup may not write there.
- If the folder of copies has no `NT SERVICE\PromptBackup` line, open **PromptBackup - Allow backup copies** from the
  Start menu again.
- How copies went: the line under **Also keep a copy in…** in Backup & restore, and the app's log
  `%ProgramData%\PromptBackup\logs\PromptBackup.out.log`: "Backup copied to …" for each checked copy, and "The newest
  backup can't be copied to … yet (…): it is tried again later" once for each new problem.

### Other places it runs

| Where | How | The second copy there |
|-------|-----|-----------------------|
| From source, any OS | `./mvnw spring-boot:run`, PostgreSQL in Docker ([running](running.md#run-from-source-spring-boot)) | Works where the person running it may write; no allow step |
| Docker image | [docker/](../docker/README.md): the app in a container, backups in the `/data/backups` volume | The folder must be a mounted volume, or the copies stay inside the container |
| Kubernetes | [k8s/kubernetes.yaml](../k8s/kubernetes.yaml): PostgreSQL and the app, each with a volume | As for Docker |
| promptbackups.com | [website/](../website/README.md): Firebase Hosting, Authentication, Firestore, Cloud Storage and the Cloud Function `api` | Not part of the app: it hands out the setup |

On Linux and macOS the page's "may not write there" line says to give the account PromptBackup runs as permission to
write to the folder.
