# 1. Where "Also keep a copy in…" lives, and what the allow step grants

- Status: proposed (PBACKUP-14)
- Date: 2026-12-19

## Context

Backups are written to `promptstore.backup.dir`, on the same disk as the database. PBACKUP-14 copies each new backup
to a second folder the person chooses (another drive, a USB drive, a folder OneDrive or Google Drive syncs), checks the
copy, waits while the drive is away and says so after 7 days. The setting must survive updates, must not travel with
backups (a folder belongs to one PC), and must be changeable from the page while the service runs.

On Windows the app service runs as LocalService, which can't write into a person's own folders.

## Decision 1: a one-row table, `backup_copies` (V43)

The folder, "Keep only the newest N copies" and the state of the last copy (name, time, problem) live in one row of a
new table, read and written by `BackupCopies`.

| Option | For | Against |
| --- | --- | --- |
| **Table (chosen)** | Changed live from the page; the copy state ("last one today 02:31, checked", "No copy for 9 days") survives restarts in the same place; the database is in `%ProgramData%\PromptBackup`, which updates keep; `BackupDocument` lists its fields, so a new table is never exported | A migration (adds only) |
| `.env` line | Already per PC | Needs a restart; the setup rewrites its own lines; the copy state would still need a table |
| A file beside the backups | No migration | A second store of settings; would sit on the very disk the copy is meant to outlive |

It follows `claude_code_keeping` (V42), the same kind of per-PC switch.

## Decision 2: the allow step grants LocalService Modify on that one folder

The Start-menu item "PromptBackup - Allow backup copies" (`installer/scripts/allow-backup-copies.ps1`) asks the running
app which folder was chosen, checks it, asks the person, and runs itself elevated (UAC) to run
`icacls "<folder>" /grant *S-1-5-19:(OI)(CI)M`: Modify for LocalService on that folder and what is in it, nothing else.
The elevated run gets the folder base64-encoded and checks it again before any change. It refuses network paths, drive
roots, links and junctions, and folders that Windows, programs or other accounts depend on (Windows, Program Files,
ProgramData, the profiles folder and whole user folders, AppData, folders on the PATH).

| Option | For | Against |
| --- | --- | --- |
| **LocalService SID (chosen)** | The account the service already runs as; the data folder is granted the same way; no change to the service | Any other service running as LocalService may write there too |
| Per-service SID (`NT SERVICE\PromptBackup`, `sc sidtype unrestricted`) | Only PromptBackup | Changes how the service is set up on every install and update; the data folder grant would need to move too |
| Run the service as the person | Writes anywhere they can | Needs their password; a much larger change of trust |

## Consequences

- An update keeps the folder and its state (`UpgradeKeepsDataTest`); a restore never brings another PC's folder.
- The uninstaller doesn't take the grant back; the folder and the copies stay the person's.
- Revisit Decision 2 with security review: a per-service SID is the tighter grant.
