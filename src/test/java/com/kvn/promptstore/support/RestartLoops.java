package com.kvn.promptstore.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

/** Restart loops for the background jobs' tests: one that pauses them, and one that lets them run. */
public final class RestartLoops {

    private RestartLoops() {
    }

    /** When this test's JVM started: a start written down before it, with its process number, was another process. */
    static Instant jvmStarted() {
        return ProcessHandle.current().info().startInstant().orElseThrow();
    }

    static String started(Instant at) {
        return at + " " + ProcessHandle.current().pid() + " started\n";
    }

    /** As after three starts in a row that each ended a minute after starting. */
    public static RestartLoop paused(Path dir) throws IOException {
        Instant jvm = jvmStarted();
        Files.writeString(dir.resolve(RestartLoop.FILE), started(jvm.minus(Duration.ofMinutes(3)))
                + started(jvm.minus(Duration.ofMinutes(2))) + started(jvm.minus(Duration.ofMinutes(1))));
        return new RestartLoop(dir, jvm, ProcessHandle.current().pid());
    }

    /** As after normal stops. */
    public static RestartLoop running(Path dir) {
        return new RestartLoop(dir, Instant.now(), ProcessHandle.current().pid());
    }
}
