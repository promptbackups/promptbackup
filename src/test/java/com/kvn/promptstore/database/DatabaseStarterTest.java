package com.kvn.promptstore.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DatabaseStarterTest {

    private static RuntimeException connectionRefused() {
        return new RuntimeException("Unable to obtain connection from database",
                new SQLException("Connection to 127.0.0.1:18432 refused", "08001"));
    }

    private static void awaitReady(DatabaseStatus status) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!status.ready() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }

    @Test
    void readyAtOnceWhenTheDatabaseAnswers() {
        DatabaseStatus status = new DatabaseStatus(Duration.ofSeconds(15));
        new DatabaseStarter(() -> { }, status, Duration.ofMillis(20)).start();
        assertThat(status.ready()).isTrue();
        assertThat(status.lastError()).isNull();
    }

    @Test
    void connectionFailuresAreRetriedInTheBackgroundUntilMigrated() throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger();
        DatabaseStatus status = new DatabaseStatus(Duration.ofSeconds(15));
        new DatabaseStarter(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw connectionRefused();
            }
        }, status, Duration.ofMillis(20)).start();

        assertThat(status.ready()).isFalse();
        assertThat(status.lastError()).contains("refused");

        awaitReady(status);
        assertThat(status.ready()).isTrue();
        assertThat(attempts.get()).isEqualTo(3);
        assertThat(status.lastError()).isNull();
    }

    @Test
    void aBrokenMigrationStillFailsStartup() {
        DatabaseStatus status = new DatabaseStatus(Duration.ofSeconds(15));
        DatabaseStarter starter = new DatabaseStarter(() -> {
            throw new IllegalStateException("Validate failed: migration checksum mismatch for version 2");
        }, status, Duration.ofMillis(20));
        assertThatThrownBy(starter::start).hasMessageContaining("checksum mismatch");
        assertThat(status.ready()).isFalse();
    }
}
