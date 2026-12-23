package com.kvn.promptstore.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * One backup copied into another folder: written under a temporary name of its own, read back and checked, given the
 * backup's time, then renamed; never replacing a file, not even one that turns up while the copy is written.
 */
class BackupCopierTest {

    @TempDir
    Path tmp;

    private Path backup(String name, int size, long seed) throws IOException {
        byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        Path dir = Files.createDirectories(tmp.resolve("backups"));
        return Files.write(dir.resolve(name), bytes);
    }

    private Path folder() throws IOException {
        return Files.createDirectories(tmp.resolve("copies"));
    }

    private static List<String> names(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void theSizeAndSha256WorkedOutWhileTheBackupWasWrittenSaveAReadAndAreWhatTheCopyIsCheckedAgainst() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 200_000, 7);
        BackupCopier.Digest known = BackupCopier.digest(source);
        int[] opened = {0};
        BackupCopier counting = new BackupCopier(p -> {
            opened[0]++;
            return Files.newInputStream(p);
        });

        BackupCopier.Copied copied = counting.copy(source, folder(), BackupCopier.tempName(), known);

        assertThat(copied.sha256()).isEqualTo(known.sha256());
        assertThat(opened[0]).as("read once, to be copied").isEqualTo(1);
        // the backup changed after it was written: the copy doesn't match what was written, so it isn't kept
        Path other = folder().resolve("other");
        Files.createDirectories(other);
        BackupCopier.Digest stale = new BackupCopier.Digest(known.size(), "0".repeat(64));
        assertThatThrownBy(() -> new BackupCopier().copy(source, other, BackupCopier.tempName(), stale))
                .isInstanceOf(BackupCopier.CheckFailed.class);
        assertThat(names(other)).isEmpty();
    }

    @Test
    void aCopyHasTheBackupsNameBytesAndTimeAndNothingTemporaryIsLeft() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 300_000, 1);
        FileTime written = FileTime.from(Instant.parse("2026-12-19T02:30:00Z"));
        Files.setLastModifiedTime(source, written);
        Path copies = folder();

        BackupCopier.Copied copied = new BackupCopier().copy(source, copies);

        assertThat(copied.name()).isEqualTo("promptbackup-20261219-023000.json.gz");
        assertThat(copied.alreadyThere()).isFalse();
        assertThat(copied.size()).isEqualTo(300_000);
        assertThat(copied.sha256()).isEqualTo(BackupCopier.digest(source).sha256()).hasSize(64);
        assertThat(Files.readAllBytes(copies.resolve(copied.name()))).isEqualTo(Files.readAllBytes(source));
        assertThat(Files.getLastModifiedTime(copies.resolve(copied.name()))).as("the backup's own time, not the copy's")
                .isEqualTo(written);
        assertThat(names(copies)).containsExactly("promptbackup-20261219-023000.json.gz");
    }

    @Test
    void theCopyIsWrittenUnderARandomTemporaryNameOfItsOwn() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 1_000, 10);
        Path copies = folder();
        String first = BackupCopier.tempName();
        String second = BackupCopier.tempName();
        assertThat(first).matches(BackupCopier.TEMP).isNotEqualTo(second).startsWith("promptbackup-copy-");

        BackupCopier seeing = new BackupCopier(path -> new FilterInputStream(Files.newInputStream(path)) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                assertThat(names(copies)).as("while it is written: only the temporary file").containsExactly(first);
                return super.read(b, off, len);
            }
        });
        seeing.copy(source, copies, first);

        assertThat(names(copies)).containsExactly("promptbackup-20261219-023000.json.gz");
        assertThatThrownBy(() -> new BackupCopier().copy(source, copies, "../elsewhere.tmp"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aFileThatIsThereAtTheTemporaryNameIsNeitherUsedNorDeleted() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 1_000, 11);
        Path copies = folder();
        String temp = BackupCopier.tempName();
        Files.writeString(copies.resolve(temp), "someone else's");

        assertThatThrownBy(() -> new BackupCopier().copy(source, copies, temp))
                .isInstanceOf(FileAlreadyExistsException.class);

        assertThat(names(copies)).containsExactly(temp);
        assertThat(Files.readString(copies.resolve(temp))).isEqualTo("someone else's");
    }

    @Test
    void anInterruptedCopyLeavesNoFileOfItsOwnAndTheEarlierCopiesIntact() throws IOException {
        Path first = backup("promptbackup-20261217-023000.json.gz", 50_000, 2);
        Path second = backup("promptbackup-20261218-023000.json.gz", 50_000, 3);
        Path copies = folder();
        new BackupCopier().copy(first, copies);
        byte[] firstCopy = Files.readAllBytes(copies.resolve(first.getFileName()));
        // the drive is pulled out half way: reading breaks after 20,000 bytes
        BackupCopier breaking = new BackupCopier(path -> new FilterInputStream(Files.newInputStream(path)) {
            private int read;

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (read >= 20_000) {
                    throw new IOException("The device is not ready");
                }
                int n = super.read(b, off, Math.min(len, 20_000 - read));
                read += Math.max(n, 0);
                return n;
            }
        });

        assertThatThrownBy(() -> breaking.copy(second, copies)).isInstanceOf(IOException.class)
                .hasMessageContaining("not ready");

        assertThat(names(copies)).containsExactly("promptbackup-20261217-023000.json.gz");
        assertThat(Files.readAllBytes(copies.resolve(first.getFileName()))).isEqualTo(firstCopy);
    }

    @Test
    void aCopyThatDoesNotMatchTheBackupIsRemovedAndNeverReplacesAGoodOne() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 40_000, 4);
        Path copies = folder();
        new BackupCopier().copy(source, copies);
        byte[] good = Files.readAllBytes(copies.resolve(source.getFileName()));
        Path newer = backup("promptbackup-20261219-140000.json.gz", 40_000, 5);
        // one byte changes on the way: the copy is complete but what is read back has another SHA-256
        BackupCopier changing = new BackupCopier(path -> {
            byte[] bytes = Files.readAllBytes(path);
            bytes[12_345] ^= 0x01;
            return new ByteArrayInputStream(bytes);
        });

        assertThatThrownBy(() -> changing.copy(newer, copies)).isInstanceOf(BackupCopier.CheckFailed.class)
                .hasMessage("the copy didn't match the backup, so it was removed");
        assertThatCode(() -> changing.copy(source, copies)).as("a good copy of the same backup is there already")
                .doesNotThrowAnyException();

        assertThat(names(copies)).containsExactly("promptbackup-20261219-023000.json.gz");
        assertThat(Files.readAllBytes(copies.resolve(source.getFileName()))).isEqualTo(good);
    }

    @Test
    void aCopyThatIsTooShortIsRemovedToo() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 10_000, 6);
        Path copies = folder();
        BackupCopier cut = new BackupCopier(path -> new ByteArrayInputStream(Files.readAllBytes(path), 0, 9_999));

        assertThatThrownBy(() -> cut.copy(source, copies)).isInstanceOf(BackupCopier.CheckFailed.class);

        assertThat(names(copies)).isEmpty();
    }

    @Test
    void theSameBackupThereAlreadyIsNotWrittenAgain() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 10_000, 7);
        Path copies = folder();
        new BackupCopier().copy(source, copies);
        BackupCopier unused = new BackupCopier(path -> {
            throw new AssertionError("nothing is read for a copy that is there already");
        });

        BackupCopier.Copied again = unused.copy(source, copies);

        assertThat(again.alreadyThere()).isTrue();
        assertThat(again.name()).isEqualTo("promptbackup-20261219-023000.json.gz");
        assertThat(names(copies)).containsExactly("promptbackup-20261219-023000.json.gz");
    }

    @Test
    void anotherFileOfTheSameNameStaysAndTheCopyTakesTheNextFreeName() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 10_000, 8);
        Path copies = folder();
        // another PC syncing into the same folder backed up at the same second
        Files.writeString(copies.resolve("promptbackup-20261219-023000.json.gz"), "another PC's backup");
        Files.writeString(copies.resolve("promptbackup-20261219-023000-1.json.gz"), "and its second one");

        BackupCopier.Copied copied = new BackupCopier().copy(source, copies);

        assertThat(copied.name()).isEqualTo("promptbackup-20261219-023000-2.json.gz");
        assertThat(BackupFiles.NAME.matcher(copied.name()).matches()).isTrue();
        assertThat(Files.readString(copies.resolve("promptbackup-20261219-023000.json.gz")))
                .isEqualTo("another PC's backup");
        assertThat(Files.readString(copies.resolve("promptbackup-20261219-023000-1.json.gz")))
                .isEqualTo("and its second one");
        assertThat(Files.readAllBytes(copies.resolve(copied.name()))).isEqualTo(Files.readAllBytes(source));
    }

    @Test
    void aFileOfTheSameNameThatCannotBeReadCountsAsAnotherFile() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 10_000, 12);
        Path copies = folder();
        // a folder of that name can't be read as a file
        Files.createDirectories(copies.resolve("promptbackup-20261219-023000.json.gz"));

        BackupCopier.Copied copied = new BackupCopier().copy(source, copies);

        assertThat(copied.name()).isEqualTo("promptbackup-20261219-023000-1.json.gz");
        assertThat(copies.resolve("promptbackup-20261219-023000.json.gz")).isDirectory();
    }

    @Test
    void aFileOfTheSameNameAndSizeWhoseDataCannotBeReadIsLeftAsItIsAndTheCopyTakesTheNextName() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 10_000, 14);
        Path copies = folder();
        // the very same backup, kept only online by a sync app: its size is there, its data can't be read
        Path there = Files.write(copies.resolve("promptbackup-20261219-023000.json.gz"), Files.readAllBytes(source));
        AclFileAttributeView acl = Files.getFileAttributeView(there, AclFileAttributeView.class);
        List<AclEntry> before = null;
        if (acl != null) {
            before = acl.getAcl();
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW)
                    .setPrincipal(there.getFileSystem().getUserPrincipalLookupService()
                            .lookupPrincipalByName(System.getProperty("user.name")))
                    .setPermissions(AclEntryPermission.READ_ATTRIBUTES, AclEntryPermission.READ_ACL,
                            AclEntryPermission.WRITE_ACL, AclEntryPermission.SYNCHRONIZE)
                    .build()));
        } else {
            assumeThat(System.getProperty("user.name")).as("root may read anything").isNotEqualTo("root");
            Files.setPosixFilePermissions(there, PosixFilePermissions.fromString("---------"));
        }
        FileTime touched = Files.getLastModifiedTime(there);
        try {
            assertThatThrownBy(() -> Files.readAllBytes(there)).isInstanceOf(IOException.class);

            BackupCopier.Copied copied = new BackupCopier().copy(source, copies);

            assertThat(copied.name()).isEqualTo("promptbackup-20261219-023000-1.json.gz");
            assertThat(Files.readAllBytes(copies.resolve(copied.name()))).isEqualTo(Files.readAllBytes(source));
            assertThat(Files.getLastModifiedTime(there)).as("never written").isEqualTo(touched);
        } finally {
            if (acl != null) {
                acl.setAcl(before);
            } else {
                Files.setPosixFilePermissions(there, PosixFilePermissions.fromString("rw-r--r--"));
            }
        }
        assertThat(Files.readAllBytes(there)).isEqualTo(Files.readAllBytes(source));
    }

    @Test
    void aFileThatTurnsUpAtTheNameWhileTheCopyIsWrittenIsNeverReplaced() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 30_000, 13);
        Path copies = folder();
        // another PC's backup of the same second is synced in while this copy is written
        BackupCopier racing = new BackupCopier(path -> {
            InputStream in = Files.newInputStream(path);
            Files.writeString(copies.resolve("promptbackup-20261219-023000.json.gz"), "synced in meanwhile");
            return in;
        });

        BackupCopier.Copied copied = racing.copy(source, copies);

        assertThat(copied.name()).isEqualTo("promptbackup-20261219-023000-1.json.gz");
        assertThat(Files.readString(copies.resolve("promptbackup-20261219-023000.json.gz")))
                .isEqualTo("synced in meanwhile");
        assertThat(Files.readAllBytes(copies.resolve(copied.name()))).isEqualTo(Files.readAllBytes(source));
        assertThat(names(copies)).containsExactly("promptbackup-20261219-023000-1.json.gz",
                "promptbackup-20261219-023000.json.gz");
    }

    @Test
    void aMissingFolderIsAnErrorAndNothingIsCreated() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 1_000, 9);
        Path gone = tmp.resolve("unplugged").resolve("PromptBackup");

        assertThatThrownBy(() -> new BackupCopier().copy(source, gone)).isInstanceOf(IOException.class);

        assertThat(tmp.resolve("unplugged")).doesNotExist();
    }

    @Test
    void theTemporaryFileIsMadeBeforeTheBackupIsRead() throws IOException {
        // a folder that can't be written to is found out first: a big backup isn't read for nothing every few minutes
        Path notThere = tmp.resolve("backups").resolve("promptbackup-20261219-023000.json.gz");
        Path gone = tmp.resolve("unplugged").resolve("PromptBackup");
        String temp = BackupCopier.tempName();

        assertThatThrownBy(() -> new BackupCopier().copy(notThere, gone, temp))
                .isInstanceOf(NoSuchFileException.class)
                .satisfies(e -> assertThat(((NoSuchFileException) e).getFile()).as("the temporary file, not the backup")
                        .isEqualTo(gone.resolve(temp).toString()));

        Path copies = folder();
        assertThatThrownBy(() -> new BackupCopier().copy(notThere, copies, temp))
                .isInstanceOf(NoSuchFileException.class);
        assertThat(names(copies)).as("the temporary file made first is removed again").isEmpty();
    }

    @Test
    void numberedNamesCountOnFromTheBackupsOwnNumber() throws IOException {
        assertThat(BackupCopier.numbered("promptbackup-20261219-023000.json.gz", 1))
                .isEqualTo("promptbackup-20261219-023000-1.json.gz");
        assertThat(BackupCopier.numbered("promptbackup-20261219-023000-1.json.gz", 2))
                .isEqualTo("promptbackup-20261219-023000-2.json.gz");
        assertThatThrownBy(() -> BackupCopier.numbered("promptbackup-20261219-023000.json.gz", 1_000_000))
                .isInstanceOf(IOException.class);

        // a backup that is the second of its second ("-1") goes on with "-2", never "-1" again
        Path second = backup("promptbackup-20261219-023000-1.json.gz", 2_000, 14);
        Path copies = folder();
        Files.writeString(copies.resolve("promptbackup-20261219-023000-1.json.gz"), "another PC's");
        assertThat(new BackupCopier().copy(second, copies).name()).isEqualTo("promptbackup-20261219-023000-2.json.gz");
    }

    @Test
    void aNumberOfMoreThanSixDigitsIsNotABackupsName() {
        assertThat(BackupFiles.NAME.matcher("promptbackup-20261219-023000-999999.json.gz").matches()).isTrue();
        assertThat(BackupFiles.NAME.matcher("promptbackup-20261219-023000-1000000.json.gz").matches()).isFalse();
        assertThat(BackupFiles.NAME.matcher("promptbackup-20261219-023000-99999999999999999999.json.gz").matches())
                .isFalse();
    }
}
