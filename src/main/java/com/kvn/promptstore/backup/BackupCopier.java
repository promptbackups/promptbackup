package com.kvn.promptstore.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serial;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Copies one backup file into another folder and checks the copy: it is written under a temporary name
 * ({@code <name>.tmp}), flushed to the disk, read back, and renamed to its own name only when its size and SHA-256
 * match the backup's. A copy that fails or doesn't match is removed, so it never takes the place of a good one, and
 * no file there is ever replaced: when the folder has a file of that name with other contents (another PC backing up
 * into the same synced folder), the copy takes the next free name ({@code -1}, {@code -2}, ...).
 */
final class BackupCopier {

    /** Opens the backup for copying: tests hand in streams that break or change bytes on the way. */
    @FunctionalInterface
    interface Source {
        InputStream open(Path backup) throws IOException;
    }

    /** The copy there: its name, size and SHA-256; {@code alreadyThere} when an identical file was there before. */
    record Copied(String name, long size, String sha256, boolean alreadyThere) {
    }

    record Digest(long size, String sha256) {
    }

    /** The copy was complete but didn't match the backup (size or SHA-256): it was removed. */
    static final class CheckFailed extends IOException {
        @Serial
        private static final long serialVersionUID = 1L;

        CheckFailed() {
            super("the copy didn't match the backup, so it was removed");
        }
    }

    private final Source source;

    BackupCopier() {
        this(Files::newInputStream);
    }

    BackupCopier(Source source) {
        this.source = source;
    }

    Copied copy(Path backup, Path folder) throws IOException {
        Digest expected = digest(backup);
        String name = backup.getFileName().toString();
        Path target = folder.resolve(name);
        for (int i = 1; Files.exists(target); i++) {
            if (Files.isRegularFile(target) && digest(target).equals(expected)) {
                return new Copied(target.getFileName().toString(), expected.size(), expected.sha256(), true);
            }
            target = folder.resolve(numbered(name, i));
        }
        Path tmp = folder.resolve(target.getFileName() + ".tmp");
        try {
            try (InputStream in = source.open(backup);
                    FileChannel out = FileChannel.open(tmp, StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                in.transferTo(Channels.newOutputStream(out));
                out.force(true); // on the disk (or the USB drive) before it is read back
            }
            if (!digest(tmp).equals(expected)) {
                throw new CheckFailed();
            }
            Files.move(tmp, target); // a rename that fails rather than replace a file of that name
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException gone) {
                e.addSuppressed(gone);
            }
            throw e;
        }
        return new Copied(target.getFileName().toString(), expected.size(), expected.sha256(), false);
    }

    /** "promptbackup-20261219-023000.json.gz", 2 → "promptbackup-20261219-023000-2.json.gz" (an earlier number goes). */
    static String numbered(String name, int n) {
        String stem = name.substring(0, name.length() - ".json.gz".length());
        return stem.replaceFirst("^(promptbackup-\\d{8}-\\d{6})-\\d+$", "$1") + "-" + n + ".json.gz";
    }

    static Digest digest(Path file) throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        long size = 0;
        byte[] buffer = new byte[1 << 16];
        try (InputStream in = Files.newInputStream(file)) {
            for (int n; (n = in.read(buffer)) > 0;) {
                sha.update(buffer, 0, n);
                size += n;
            }
        }
        return new Digest(size, HexFormat.of().formatHex(sha.digest()));
    }
}
