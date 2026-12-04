package com.kvn.promptstore.database;

import java.time.Duration;

/** Whether the database has been reached and migrated since startup, and the last connection error if not. */
public class DatabaseStatus {

    private final Duration retryInterval;
    private volatile boolean ready;
    private volatile String lastError;

    public DatabaseStatus(Duration retryInterval) {
        this.retryInterval = retryInterval;
    }

    public boolean ready() {
        return ready;
    }

    public String lastError() {
        return lastError;
    }

    public Duration retryInterval() {
        return retryInterval;
    }

    void markReady() {
        lastError = null;
        ready = true;
    }

    void markUnavailable(String reason) {
        lastError = reason;
    }

    /** "The database is not reachable yet, retrying every 15 s (Connection refused)". */
    public String describe() {
        return "The database is not reachable yet, retrying every " + retryInterval.toSeconds() + " s ("
                + (lastError == null ? "starting" : lastError) + ")";
    }
}
