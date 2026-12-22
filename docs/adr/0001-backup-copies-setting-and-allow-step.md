# 1. Where "Also keep a copy in…" lives, and what the allow step grants

- Status: accepted (PBACKUP-14)
- Date: 2026-12-19; revised 2026-12-22 after the code and security reviews

## Context

Backups are written to `promptstore.backup.dir`, on the same disk as the database. PBACKUP-14 copies each new backup
to a second folder the person chooses (another drive, a USB drive, a folder OneDrive or Google Drive syncs), checks the
copy (it is read back: same size and SHA-256 as the backup), waits while the drive is away and says so after 7 days.
The setting must survive updates, must not travel with backups (a folder belongs to one PC), and must be changeable
from the page while the service runs.

On Windows the app service runs as LocalService, which can't write into a person's own folders.

## Decision 1: a one-row table, `backup_copies`, and a record of each copy, `backup_copy_file` (V43)

The folder, "Keep only the newest N copies" and the state of the last copy (name, time, problem, failures in a row)
live in one row of `backup_copies`, read and written by `BackupCopies`. Each copy this PC makes is written down in
`backup_copy_file` (folder, name, size, SHA-256): "Keep only the newest N" deletes only older copies this PC made that
still match what was written down, so other PCs' backups in a synced folder, exports with the same names and every
other file stay; a backup there that this PC didn't make is restored only once the person confirms it.

| Option | For | Against |
| --- | --- | --- |
| **Tables (chosen)** | Changed live from the page; the copy state ("last one today 02:31, checked", "No copy for 9 days") survives restarts in the same place; the database is in `%ProgramData%\PromptBackup`, which updates keep; `BackupDocument` lists its fields, so a new table is never exported | A migration (adds only) |
| `.env` line | Already per PC | Needs a restart; the setup rewrites its own lines; the copy state would still need a table |
| A file beside the backups | No migration | A second store of settings; would sit on the very disk the copy is meant to outlive |

It follows `claude_code_keeping` (V42), the same kind of per-PC switch.

## Decision 2: the allow step grants PromptBackup's own service SID Modify on that one folder

The Start-menu item "PromptBackup - Allow backup copies" (`installer/scripts/allow-backup-copies.ps1`) asks the running
app which folder was chosen, checks it, asks the person, and runs itself elevated (UAC) to give
`NT SERVICE\PromptBackup`'s SID Modify on that folder and what is in it: the app's service alone, nothing else.
`setup-services.ps1` runs `sc.exe sidtype PromptBackup unrestricted` on every install and update, so that SID is in the
service's token; the service still runs as LocalService, and the data folder's grants are unchanged.

The entry is written by hand, not with `icacls /grant`: icacls (like any `SetNamedSecurityInfo` caller) works out again
what the folder and everything in it inherit from the folder above. A folder made elsewhere and moved on the same drive
keeps its old entries until then, so icacls would quietly give it, and the copies in it, whatever its new parent gives
(the review's case: Authenticated Users Modify). The elevated run reads each permission block on its own handle (the
folder and each file in it, which it holds open), adds one entry (on the folder for itself, files and folders made in
it; on each file as passed on from the folder, where Windows would put it) and writes it back as it is with
`SetKernelObjectSecurity`, which works nothing out. Then it reads them all again and compares what everyone else may do
(per person or group, allowed or denied, on the folder itself, on folders and on files made in it, generic rights
spelled out) with before: any difference, or any error, puts every block back byte for byte (the "inherited
automatically" mark too) and checks it is. It says "the access was taken away again" or "Nothing was changed" only
when that check passed; otherwise it exits 5 and says where to remove `NT SERVICE\PromptBackup` by hand. A folder with
no permissions at all (everyone may use it) is refused, and a drive that keeps none (FAT32, exFAT) needs nothing.

The checks, in the person's run and again in the elevated one:

- The folder: on a drive of this PC (its drive letter stands for a disk volume: no network drive, no subst, not
  Google Drive's own drive), not a whole drive, no link on the way, no invisible format characters in its name as
  typed or in its real name, and not in a folder Windows, programs or other accounts depend on (Windows, Program
  Files* and the like on any drive, ProgramData, the profiles folder, whole user folders and whole known folders such
  as Documents or OneDrive wherever they were moved, AppData, dot-folders, Public, Default, folders on the PATH). The
  elevated run may be another account (an administrator's), so the person's run passes its own known folders and PATH
  folders along, and the elevated run checks against both its own and those.
- What is in it (an allow list): nothing, or only PromptBackup's own files (its backups, the copy being written, the
  write test) and the files File Explorer adds by itself (desktop.ini, Thumbs.db), none a link or a hard link, no
  folders.

The elevated run holds every folder on the way open, from the drive root down, shared for reading only, until the
entries are written and checked, so none can be renamed or swapped for a junction meanwhile (the handles ask for
`FILE_LIST_DIRECTORY`: Windows doesn't apply the share mode of a handle with `FILE_READ_ATTRIBUTES` alone). It compares
the held folder's final path with the checked one, and checks the contents again after writing: anything that turned up
meanwhile (a folder made in it, a hard link in that, and the entry they took on from the folder), a block that doesn't
read back as written, or any error has the access taken away again. The entry something made meanwhile took on is
recognised by what it is (the SID, Modify, passed on as from the folder), not by Windows' "inherited" flag: in a folder
whose permissions aren't marked "inherited automatically" (set by older tools) Windows doesn't set it. Only an entry of
exactly that shape is taken away, but from everything that arrived during the window, whatever gave it: the same shape
comes from an administrator's "Modify" for NT SERVICE\PromptBackup in Explorer, and from earlier runs of this step on
other folders. That includes a file that arrived through a hard link: NTFS keeps one set of permissions per file, so
the entry goes from that file everywhere it is. A link loses it too, but isn't followed. What was there before is known
by its file ID (not its name, which something new may have taken), and a folder whose contents can't be read is said
(exit 5), as is anything that couldn't be changed; every change is read back before the person is told the access was
taken away. Something made in the folder and moved out of it before the undo keeps the entry: the undo can't find it.
When the elevated run gives nothing, it says why through a named pipe the
person's run opened (text only, at most 1000 characters; it connects for identification only), and the person reads
that reason.

| Option | For | Against |
| --- | --- | --- |
| **Per-service SID (chosen)** | Only PromptBackup's service may write there | `sc.exe sidtype` on every install and update (one line in the setup) |
| LocalService SID | The account the service already runs as; no change to the service | Any other service running as LocalService may write there too |
| Run the service as the person | Writes anywhere they can | Needs their password; a much larger change of trust |

## Consequences

- An update keeps the folder, its state and the records (`UpgradeKeepsDataTest`); a restore never brings another PC's
  folder.
- The uninstaller doesn't take the grant back; the folder and the copies stay the person's.
- A folder with anything but PromptBackup's backups (and File Explorer's desktop.ini or Thumbs.db) in it can't be
  allowed: the person makes a new folder for the copies.
- Google Drive's "Stream files" drive (G:) exists only for the person signed in, never for the service: it is refused
  by name, and the page says to use Mirror files and a folder inside My Drive.
- The setup sets the program folder's permissions wherever it is installed: it refuses a program folder with a link in
  it, makes Administrators the owner of all of it, replaces the folder's own entries (Administrators and SYSTEM change
  it; users, LocalService and app packages read and run it), and lets everything in it take only those.
