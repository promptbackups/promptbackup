package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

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
