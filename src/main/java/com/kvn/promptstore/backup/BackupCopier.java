package com.kvn.promptstore.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serial;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Copies one backup file into another folder and checks the copy: it is written under a temporary name of its own
 * ({@code promptbackup-copy-<random>.tmp}, made new, never an existing file or a link; made before the backup is read,
 * so a folder PromptBackup may not write to costs no reading), flushed to the disk, given the
 * backup's own last-modified time, read back, and renamed to the backup's name only when what was read back has the
 * backup's size and SHA-256. A copy that fails or doesn't match is removed, so it never takes the place of a good one,
 * and no file there is ever replaced: when the folder has a file of that name with other contents (another PC backing
 * up into the same synced folder), or one that can't be read, the copy takes the next free number after the backup's
 * own ({@code -1}, {@code -2}, ...; a backup named {@code ...-1} goes on with {@code -2}), also when such a file turns
 * up while the copy is written.
 */
final class BackupCopier {

    /** The temporary name of a copy under way. */
    static final Pattern TEMP = Pattern.compile("promptbackup-copy-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.tmp");
    /** The highest number a copy's name takes ({@link BackupFiles#NAME}: up to six digits). */
    static final int MAX_NUMBER = 999_999;
    private static final Pattern NUMBERED = Pattern.compile("(promptbackup-\\d{8}-\\d{6})(?:-(\\d{1,6}))?\\.json\\.gz");
    private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;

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

    /** The copy was complete but what was read back didn't match the backup (size or SHA-256): it was removed. */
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

    /** A new temporary name ({@link #TEMP}). */
    static String tempName() {
        return "promptbackup-copy-" + UUID.randomUUID() + ".tmp";
    }

    Copied copy(Path backup, Path folder) throws IOException {
        return copy(backup, folder, tempName());
    }

    /** Copies {@code backup} into {@code folder} through the temporary file {@code tempName} ({@link #TEMP}). */
    Copied copy(Path backup, Path folder, String tempName) throws IOException {
        return copy(backup, folder, tempName, null);
    }

    /**
     * Like {@link #copy(Path, Path, String)}, with the backup's size and SHA-256 when they are known ({@code known},
     * worked out while it was written): the backup isn't read for them, and the copy is checked against them.
     */
    Copied copy(Path backup, Path folder, String tempName, Digest known) throws IOException {
        if (!TEMP.matcher(tempName).matches()) {
            throw new IllegalArgumentException("not a temporary name of a copy: " + tempName);
        }
        String name = backup.getFileName().toString();
        Matcher parts = NUMBERED.matcher(name);
        if (!parts.matches()) {
            throw new IllegalArgumentException("not a backup's name: " + name);
        }
        Path tmp = folder.resolve(tempName);
        boolean made = false;
        boolean moved = false;
        try {
            Digest expected;
            FileTime modified;
            int number = parts.group(2) == null ? 0 : Integer.parseInt(parts.group(2));
            Path target = folder.resolve(name);
            // the temporary file first: a folder PromptBackup may not write to is found before the backup is read
            try (FileChannel out = FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                    NOFOLLOW)) {
                made = true;
                expected = known != null ? known : digest(backup);
                modified = Files.getLastModifiedTime(backup);
                while (Files.exists(target, NOFOLLOW)) {
                    if (same(target, expected)) {
                        return new Copied(target.getFileName().toString(), expected.size(), expected.sha256(), true);
                    }
                    target = folder.resolve(numbered(name, ++number));
                }
                try (InputStream in = source.open(backup)) {
                    in.transferTo(Channels.newOutputStream(out));
                }
                out.force(true); // on the disk (or the USB drive) before it is read back
            }
            Files.setLastModifiedTime(tmp, modified); // the list and the restore show the backup's own time
            if (!digest(tmp).equals(expected)) {
                throw new CheckFailed();
            }
            while (true) {
                try {
                    Files.move(tmp, target); // a rename that fails rather than replace a file of that name
                    moved = true;
                    return new Copied(target.getFileName().toString(), expected.size(), expected.sha256(), false);
                } catch (FileAlreadyExistsException e) {
                    // a file of that name turned up while the copy was written: it stays
                    if (same(target, expected)) {
                        return new Copied(target.getFileName().toString(), expected.size(), expected.sha256(), true);
                    }
                    target = folder.resolve(numbered(name, ++number));
                }
            }
        } finally {
            if (made && !moved) { // only the file this copy made: never one that was there before
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException e) {
                    // left for now: the caller wrote its name down and removes it before the next copy
                }
            }
        }
    }

    /**
     * The backup's name, with or without its own number, given the number {@code n} instead (1 to 999999):
     * ("promptbackup-20261219-023000.json.gz", 1) → "promptbackup-20261219-023000-1.json.gz", and
     * ("promptbackup-20261219-023000-1.json.gz", 2) → "promptbackup-20261219-023000-2.json.gz".
     */
    static String numbered(String name, int n) throws IOException {
        if (n > MAX_NUMBER) {
            throw new IOException("there are too many files named like " + name + " there");
        }
        Matcher parts = NUMBERED.matcher(name);
        if (!parts.matches() || n < 1) {
            throw new IllegalArgumentException(name + ", " + n);
        }
        return parts.group(1) + "-" + n + ".json.gz";
    }

    /** True when the file there is the backup: a file (not a link) of the same size and SHA-256 that can be read. */
    static boolean same(Path file, Digest expected) {
        try {
            BasicFileAttributes there = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW);
            return there.isRegularFile() && there.size() == expected.size() && digest(file).equals(expected);
        } catch (IOException | RuntimeException e) {
            return false; // can't be read: it counts as another file
        }
    }

    /** The size and SHA-256 of a file, never through a link. */
    static Digest digest(Path file) throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        long size = 0;
        byte[] buffer = new byte[1 << 16];
        try (InputStream in = Files.newInputStream(file, NOFOLLOW)) {
            for (int n; (n = in.read(buffer)) > 0;) {
                sha.update(buffer, 0, n);
                size += n;
            }
        }
        return new Digest(size, HexFormat.of().formatHex(sha.digest()));
    }
}
