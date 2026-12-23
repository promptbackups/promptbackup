package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.junit.jupiter.api.Assumptions.abort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The temporary copies of Import from VS Code, and what a later start does with what it finds. */
class TempCopiesTest {

    @TempDir
    private Path temp;

    private static Path aged(Path path) throws IOException {
        return Files.setLastModifiedTime(path, FileTime.from(Instant.now().minus(TempCopies.UNCLAIMED).minusSeconds(60)));
    }

    @Test
    void theFolderOfARunningInstanceIsLeftHoweverOld() throws IOException {
        try (TempCopies running = new TempCopies(temp); TempCopies starting = new TempCopies(temp)) {
            Path copy = running.create();
            aged(running.folder());

            starting.removeLeftovers();

            assertThat(copy).exists();
        }
    }

    @Test
    void whatAStoppedInstanceLeftGoes() throws IOException {
        Path left = Files.createDirectory(temp.resolve(TempCopies.PREFIX + "123"));
        Files.createFile(left.resolve(TempCopies.LOCK)); // no process holds it
        Files.createFile(left.resolve("7.tmp"));

        new TempCopies(temp).removeLeftovers();

        assertThat(left).doesNotExist();
    }

    @Test
    void anEarlierVersionsCopiesGoOnceNothingCanStillBeReadingThem() throws IOException {
        Path fresh = Files.createFile(temp.resolve(TempCopies.PREFIX + "1.tmp"));
        Path old = Files.createFile(temp.resolve(TempCopies.PREFIX + "2.tmp"));
        Path other = Files.createFile(temp.resolve("promptbackup-chats-3.tmp"));
        aged(old);
        aged(other);

        new TempCopies(temp).removeLeftovers();

        assertThat(fresh).exists();
        assertThat(old).doesNotExist();
        assertThat(other).as("another import's").exists();
    }

    @Test
    void theNamesMadeHereAreTheOnesTheCleanUpKnows() throws IOException {
        try (TempCopies copies = new TempCopies(temp)) {
            Path copy = copies.create();

            assertThat(copies.folder().getFileName().toString()).matches(TempCopies.PREFIX + "\\d+");
            assertThat(copy.getFileName().toString()).matches("\\d+\\.tmp");
        }
    }

    @Test
    void onlyCopiesAndTheLockAreEverDeleted() throws IOException {
        Path left = Files.createDirectory(temp.resolve(TempCopies.PREFIX + "123"));
        Path notes = Files.createFile(left.resolve("notes.txt"));
        Path theirs = Files.createFile(left.resolve("report.tmp"));
        Path numbered = Files.createFile(left.resolve("7.tmp.txt"));
        Path copy = Files.createFile(left.resolve("7.tmp"));
        Path list = Files.createFile(temp.resolve(TempCopies.PREFIX + "list.txt"));
        Path loose = Files.createFile(temp.resolve(TempCopies.PREFIX + "notes.tmp"));
        aged(left);
        aged(list);
        aged(loose);

        new TempCopies(temp).removeLeftovers();

        assertThat(notes).exists();
        assertThat(theirs).exists();
        assertThat(numbered).exists();
        assertThat(list).exists();
        assertThat(loose).exists();
        assertThat(copy).doesNotExist();
    }

    @Test
    void aFolderWithANameWeDoNotMakeIsLeftWholly() throws IOException {
        Path mine = Files.createDirectory(temp.resolve(TempCopies.PREFIX + "mine"));
        Path copy = Files.createFile(mine.resolve("7.tmp"));
        Path lock = Files.createFile(mine.resolve(TempCopies.LOCK));
        aged(mine);

        new TempCopies(temp).removeLeftovers();

        assertThat(copy).exists();
        assertThat(lock).exists();
    }

    /** A folder of the person's own, old, with a file a copy could be taken for. */
    private Path elsewhere() throws IOException {
        Path folder = Files.createDirectory(temp.resolve("elsewhere"));
        Files.createFile(folder.resolve("7.tmp"));
        aged(folder);
        return folder;
    }

    @Test
    void aWindowsJunctionWithTheNameIsNeverFollowed() throws Exception {
        assumeThat(System.getProperty("os.name")).startsWith("Windows");
        Path elsewhere = elsewhere();
        Path junction = temp.resolve(TempCopies.PREFIX + "111");
        Process mklink = new ProcessBuilder("cmd", "/c", "mklink", "/J", junction.toString(), elsewhere.toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertThat(mklink.waitFor()).isZero();
        try {
            new TempCopies(temp).removeLeftovers();

            assertThat(elsewhere.resolve("7.tmp")).exists();
            assertThat(junction).exists();
        } finally {
            Files.deleteIfExists(junction); // the junction only
        }
    }

    @Test
    void aSymbolicLinkWithTheNameIsNeverFollowed() throws IOException {
        Path elsewhere = elsewhere();
        Path link = temp.resolve(TempCopies.PREFIX + "222");
        try {
            Files.createSymbolicLink(link, elsewhere);
        } catch (IOException | UnsupportedOperationException e) {
            abort("This account can't make symbolic links: " + e.getMessage());
        }

        new TempCopies(temp).removeLeftovers();

        assertThat(elsewhere.resolve("7.tmp")).exists();
        assertThat(link).exists();
    }

    @Test
    void closingTakesTheFolderAndItsCopiesAway() throws IOException {
        TempCopies copies = new TempCopies(temp);
        Path copy = copies.create();
        Path folder = copies.folder();

        copies.close();

        assertThat(copy).doesNotExist();
        assertThat(folder).doesNotExist();
        assertThat(copies.create()).exists(); // and one is made again when needed
        copies.close();
    }
}
