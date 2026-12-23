package com.kvn.promptstore.tagging;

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
class TagBackfillTest {

    private final DatabaseStatus ready = new DatabaseStatus(Duration.ZERO) {
        @Override
        public boolean ready() {
            return true;
        }
    };

    private void run(RestartLoop loop) {
        new TagBackfill(ready, null, null, loop).run(); // with nothing to read from: reading anything throws
    }

    @Test
    void aRestartLoopPausesIt(@TempDir Path dir) throws IOException {
        assertThatCode(() -> run(RestartLoops.paused(dir))).doesNotThrowAnyException();
        assertThatThrownBy(() -> run(RestartLoops.running(dir))).as("runs when not paused")
                .isInstanceOf(NullPointerException.class);
    }
}
