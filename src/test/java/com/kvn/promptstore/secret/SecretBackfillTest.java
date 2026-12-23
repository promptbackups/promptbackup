package com.kvn.promptstore.secret;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.support.RestartLoop;
import com.kvn.promptstore.support.RestartLoops;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The job reads nothing while a restart loop has paused it (PBACKUP-30 security review M2). */
class SecretBackfillTest {

    private final DatabaseStatus ready = new DatabaseStatus(Duration.ZERO) {
        @Override
        public boolean ready() {
            return true;
        }
    };

    private void run(RestartLoop loop) {
        new SecretBackfill(ready, null, loop).run(); // with nothing to read from: reading anything throws
    }

    @Test
    void aRestartLoopPausesIt(@TempDir Path dir) throws IOException {
        assertThatCode(() -> run(RestartLoops.paused(dir))).doesNotThrowAnyException();
        assertThatThrownBy(() -> run(RestartLoops.running(dir))).as("runs when not paused")
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void chatsTooBigToShareABatchAreReadOneAfterAnotherInOneRun(@TempDir Path dir) throws IOException {
        // re-review: a batch of chats too big to share it has fewer than BATCH of them, and that ended the run: a
        // chat of 40,000,000 characters a run, one run every few seconds
        java.util.Deque<Integer> batches = new java.util.ArrayDeque<>(java.util.List.of(1, 1, 1, 0, 5));
        SecretService service = new SecretService(null) {
            @Override
            public int indexPending(int limit) {
                return batches.pop();
            }
        };
        new SecretBackfill(ready, service, RestartLoops.running(dir)).run();
        org.assertj.core.api.Assertions.assertThat(batches).as("read until a batch found nothing").containsExactly(5);
    }
}
