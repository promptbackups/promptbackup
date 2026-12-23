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

Writing: one pass with a Jackson `JsonGenerator` into gzip; each picture is read from the database 128 KB at a time
(`StoredFile`) and base64-encoded as it is written. The file's size and SHA-256 are worked out on the way and passed to
the copies (`BackupWritten`).

Restoring (Import, a backup in the backups folder, a copy): the file is read twice, never whole. First everything but
`attachments`, which a streaming parser skips without unpacking: each list (workspaces, chats, notes and the rest) is
read straight into its rows, and a name PromptBackup doesn't write is read past, never kept. This is validated (JSON
with no field twice in one object, format, version, gzip to its end) before anything is written. Then, in one
transaction, the pictures one at a time, before the chats and notes: the pictures take the longest and need no locks,
so a chat saved meanwhile into one of the backup's workspaces waits only while the chats and notes are written (they
take the workspaces' and chats' locks). Each picture is unpacked into a temporary file in the backups folder (hashed on
the way, at most 1 GB), checked and sent to the database from that file (`SqlBinaryValue`); one already stored is read
past, not unpacked (when its id comes before its data, as PromptBackup writes it). Its other fields are read whole, so
each may have at most 64 KB (stored ones have at most 2,000 characters). An upload is first written to the backups
folder as it arrives, once its first bytes show gzip or JSON, and only while that leaves at least 256 MB free on the
drive (the database and Windows need it). The fields of a picture may come in any order.

| Option | For | Against |
| --- | --- | --- |
| **Stream, two passes (chosen)** | Same file and format; memory doesn't grow with the pictures (about 50 MB kept with 1 GB of them); damage is found before anything is restored | Reads the file twice; temporary files in the backups folder |
| A larger heap | One line | Only moves the limit; the PC's memory is the person's |
| A new format (pictures as separate entries, e.g. a zip) | Pictures read straight from the archive | Old backups need the old reader anyway; copies and downloads change; a format version to keep for ever |

The limit on what the copies' Restore reads into memory now applies only to the chats and notes of a backup another PC
made (`restoreLimit`: a quarter of the heap, at least 64 MB): their bytes once unpacked, the pictures left out by the
JSON reader's own count of where they start and end, and the parts of their JSON (names, values, brackets), at most one
for every 32 bytes, since small parts take more memory than their bytes. Pictures don't count, so every copy can be
restored from the folder of the copies. Import and the backups folder have no such limit: the chats and notes of a
backup are held in memory while they are restored.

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

- `BackupHeapTest` (opt-in: `mvn test -Pheap-test`) backs up, downloads and restores 1 GB of pictures in a 512 MB heap
  over HTTP, the app answering meanwhile and nothing left in the backups folder, and reads past or refuses files made
  to fill the memory (the security review's r1b and r2) through Import and the copies. The `heap-test` profile in
  pom.xml sets the heap: `-DargLine=-Xmx512m` is overridden by an `<argLine>` in the build's surefire configuration
  (the Mockito agent of PBACKUP-13).
- Pictures are read 128 KB at a time, so neither a chunk nor the driver's hex text of it (twice as long) is a G1
  "humongous" object in a 512 MB heap (half of a 1 MB region or more). With 1 MB chunks they were: they went straight
  to the old generation and filled it between collections, and once a collection couldn't move them (an evacuation
  failure, 508 MB to 45 MB of 512 MB, 467 humongous regions) while a backup was written.
- The backups folder needs free space for the backup being written, an upload being restored (and 256 MB besides) and
  one picture.
