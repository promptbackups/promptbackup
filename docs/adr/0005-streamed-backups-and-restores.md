# 5. Backups and restores of any size in a 512 MB service

- Status: accepted (PBACKUP-30)
- Date: 2026-12-22

## Context

The installed service runs with a 512 MB heap. A backup held every picture in memory while it was written, and a
restore read the whole file, then each picture, into byte arrays: with about 300 MB of pictures Back up now ran out of
memory and was answered "database is not reachable", and the JVM went on half broken. A backup must stay one
`.json.gz` file in the same format (version 2), so backups made by 1.25.0 restore, and copies, downloads and Import
keep working on single files.

## Decision 1: stream both ways, the format unchanged

Writing: one pass with a Jackson `JsonGenerator` into gzip; each picture is read from the database 1 MB at a time
(`StoredFile`) and base64-encoded as it is written. The file's size and SHA-256 are worked out on the way and passed to
the copies (`BackupWritten`).

Restoring (Import, a backup in the backups folder, a copy): the file is read twice, never whole. First everything but
`attachments`, which a streaming parser skips without unpacking; this is validated (JSON, format, version, gzip to its
end) before anything is written. Then, in one transaction with the rest, the pictures one at a time: each is unpacked
into a temporary file in the backups folder (hashed on the way, at most 1 GB), checked and sent to the database from
that file (`SqlBinaryValue`); one already stored is read past, not unpacked (when its id comes before its data, as
PromptBackup writes it). An upload is first written to the backups folder as it arrives. The fields of a picture may come
in any order; a field given twice counts once, the last.

| Option | For | Against |
| --- | --- | --- |
| **Stream, two passes (chosen)** | Same file and format; memory doesn't grow with the pictures (about 50 MB kept with 1 GB of them); damage is found before anything is restored | Reads the file twice; temporary files in the backups folder |
| A larger heap | One line | Only moves the limit; the PC's memory is the person's |
| A new format (pictures as separate entries, e.g. a zip) | Pictures read straight from the archive | Old backups need the old reader anyway; copies and downloads change; a format version to keep for ever |

The limit on what the copies' Restore reads into memory now applies only to the chats and notes of a backup another PC
made (`restoreLimit`); pictures don't count, so every copy can be restored from the folder of the copies.

## Decision 2: a failed backup is said until one is written; the service ends when memory runs out

`BackupFiles` keeps why the last backup failed (memory, stopped, disk_full, database, failed) and writes it down in the
backups folder (`last-backup-failed.txt`), so Backup & restore says it after a restart too, until a backup is written.
When PromptBackup starts, a backup left half written (`*.json.gz.tmp`) is said as "stopped while writing it", and what
a cut-off restore left is deleted. A file instead of a table: no migration, and it lives with the backups it is about.

The service runs with `-XX:+ExitOnOutOfMemoryError` (so does the Docker image): running out of memory ends the JVM, the
service host reports it, and Windows' failure actions start it again. An `OutOfMemoryError` anywhere in the causes is
answered "PromptBackup ran out of memory", never "database is not reachable" (the driver reports one met while reading
results as SQLState 53200).

## Consequences

- `BackupHeapTest` (opt-in, `-Dpromptstore.heapTest=true -DargLine=-Xmx512m`) backs up, downloads and restores 1 GB of
  pictures in a 512 MB heap over HTTP.
- While a backup is written, the 1 MB chunks the pictures are read in are G1 "humongous" objects: the old generation
  fills with them between collections (they are freed at the next one). Smaller chunks would keep them young; not
  needed for now.
- The backups folder needs free space for the backup being written, an upload being restored and one picture.
