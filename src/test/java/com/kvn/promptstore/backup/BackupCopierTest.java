package com.kvn.promptstore.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One backup copied into another folder: written under a temporary name, checked, then renamed; never replacing. */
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
    void aCopyHasTheBackupsNameAndBytesAndNothingTemporaryIsLeft() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 300_000, 1);
        Path copies = folder();

        BackupCopier.Copied copied = new BackupCopier().copy(source, copies);

        assertThat(copied.name()).isEqualTo("promptbackup-20261219-023000.json.gz");
        assertThat(copied.alreadyThere()).isFalse();
        assertThat(copied.size()).isEqualTo(300_000);
        assertThat(copied.sha256()).isEqualTo(BackupCopier.digest(source).sha256()).hasSize(64);
        assertThat(Files.readAllBytes(copies.resolve(copied.name()))).isEqualTo(Files.readAllBytes(source));
        assertThat(names(copies)).containsExactly("promptbackup-20261219-023000.json.gz");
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
        // one byte changes on the way: the copy is complete but its SHA-256 differs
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
    void aMissingFolderIsAnErrorAndNothingIsCreated() throws IOException {
        Path source = backup("promptbackup-20261219-023000.json.gz", 1_000, 9);
        Path gone = tmp.resolve("unplugged").resolve("PromptBackup");

        assertThatThrownBy(() -> new BackupCopier().copy(source, gone)).isInstanceOf(IOException.class);

        assertThat(tmp.resolve("unplugged")).doesNotExist();
    }

    @Test
    void numberedNamesCountOnFromTheBackupsTime() {
        assertThat(BackupCopier.numbered("promptbackup-20261219-023000.json.gz", 1))
                .isEqualTo("promptbackup-20261219-023000-1.json.gz");
        assertThat(BackupCopier.numbered("promptbackup-20261219-023000-1.json.gz", 2))
                .isEqualTo("promptbackup-20261219-023000-2.json.gz");
    }
}
