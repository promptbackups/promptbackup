package com.kvn.promptstore.backup;

/** A new backup file is in the backups folder (nightly or Back up now): {@link BackupCopies} copies it. */
record BackupWritten(String name) {
}
