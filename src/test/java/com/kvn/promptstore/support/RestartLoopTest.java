package com.kvn.promptstore.support;

import static com.kvn.promptstore.support.RestartLoops.jvmStarted;
import static com.kvn.promptstore.support.RestartLoops.started;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * A restart loop pauses the background jobs that read every chat (PBACKUP-30 security review M2: with large pending
 * chats every start ran out of memory about 12 seconds after it, and Windows restarted it for ever).
 */
class RestartLoopTest {

    @TempDir
    Path dir;

    private final long pid = ProcessHandle.current().pid();

    private Path record() {
        return dir.resolve(RestartLoop.FILE);
    }

    private static Instant minutes(Instant at, int minutes) {
        return at.plus(Duration.ofMinutes(minutes));
    }

    @Test
    void threeUnexpectedEndsInARowEachSoonAfterStartingPauseTheBackgroundWork() throws IOException {
        RestartLoop loop = RestartLoops.paused(dir);

        assertThat(loop.paused()).isTrue();
        assertThat(loop.message()).isEqualTo(RestartLoop.PAUSED).startsWith(
                "PromptBackup stopped unexpectedly 3 times in a row soon after starting, so its background work is"
                        + " paused:");
        assertThat(Files.readAllLines(record())).hasSize(4).last().isEqualTo(jvmStarted() + " " + pid + " started");
    }

    @Test
    void aNormalStopAmongThemAGapOfOverTenMinutesOrFewerEndsDoNot() throws IOException {
        Instant jvm = jvmStarted();
        String two = started(minutes(jvm, -2)) + started(minutes(jvm, -1));
        for (String before : List.of(
                started(minutes(jvm, -3)).replace("started", "stopped") + two, // stopped normally
                started(minutes(jvm, -14)) + two,                              // 12 minutes before the next start
                two,                                                           // two ends only
                started(minutes(jvm, -3)) + started(minutes(jvm, -2)) + started(minutes(jvm, 1)))) { // still running
            Files.writeString(record(), before);
            assertThat(new RestartLoop(dir, minutes(jvm, 2), pid).paused()).as(before).isFalse();
        }
        Files.writeString(record(), started(minutes(jvm, -3)) + two);
        assertThat(new RestartLoop(dir, minutes(jvm, 11), pid).paused()).as("11 minutes after the last").isFalse();
    }

    @Test
    void aNormalStopIsWrittenDownSoTheNextStartRunsTheWorkAgain() throws IOException {
        RestartLoop loop = RestartLoops.paused(dir);
        loop.stopped();

        assertThat(Files.readAllLines(record())).last().isEqualTo(jvmStarted() + " " + pid + " stopped");
        assertThat(new RestartLoop(dir, minutes(jvmStarted(), 1), pid).paused()).isFalse();
    }

    @Test
    void theRecordKeepsTheLastSixStartsAndSkipsLinesItCantRead() throws IOException {
        Instant jvm = jvmStarted();
        Files.writeString(record(), "nonsense\n" + started(minutes(jvm, -20)).replace("started", "crashed"));
        for (int i = 0; i < 8; i++) {
            new RestartLoop(dir, minutes(jvm, i), pid).stopped();
        }
        assertThat(Files.readAllLines(record())).hasSize(6).first().isEqualTo(minutes(jvm, 2) + " " + pid + " stopped");
    }

    @Test
    void aRecordThatIsntASmallFileIsNeitherReadNorWrittenThrough() throws IOException {
        Files.writeString(record(), started(Instant.EPOCH).repeat(200)); // over 4 KB
        assertThat(new RestartLoop(dir, Instant.now(), pid).paused()).isFalse();
        assertThat(Files.readAllLines(record())).hasSize(1); // started afresh

        Path elsewhere = Files.writeString(dir.resolve("elsewhere.txt"), "keep me");
        Files.delete(record());
        Files.createLink(record(), elsewhere);
        new RestartLoop(dir, Instant.now(), pid);
        assertThat(elsewhere).hasContent("keep me");
        assertThat(Files.readString(record())).endsWith(" started\n");
        assertThat(dir.resolve(RestartLoop.FILE + ".tmp")).doesNotExist();
    }

    @Test
    void thePageIsToldWhetherTheWorkIsPausedAndWhy() throws IOException {
        MockMvcTester paused = MockMvcTester.of(new BackgroundController(RestartLoops.paused(dir)));
        assertThat(paused.get().uri("/api/background")).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("{\"paused\": true}")
                .extractingPath("$.message").isEqualTo(RestartLoop.PAUSED);

        Files.delete(record());
        MockMvcTester running = MockMvcTester.create(
                MockMvcBuilders.standaloneSetup(new BackgroundController(RestartLoops.running(dir))).build());
        assertThat(running.get().uri("/api/background")).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("{\"paused\": false, \"message\": null}");
    }
}
