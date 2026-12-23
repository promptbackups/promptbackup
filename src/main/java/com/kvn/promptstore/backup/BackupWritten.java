package com.kvn.promptstore.backup;

/**
 * A new backup file is in the backups folder (nightly or Back up now): {@link BackupCopies} copies it. {@code digest}
 * is its size and SHA-256, worked out while it was written, so they needn't be read again.
 */
record BackupWritten(String name, BackupCopier.Digest digest) {
}
