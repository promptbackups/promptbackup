package com.kvn.promptstore.database;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the migrations once at startup. When the database cannot be reached (the service started before the network or
 * the k8s cluster) the app still starts and a daemon thread retries every {@code retryInterval} until the migrations
 * run; any other failure (a broken migration) still fails startup.
 */
public class DatabaseStarter {

    private static final Logger log = LoggerFactory.getLogger(DatabaseStarter.class);

    private final Runnable migrate;
    private final DatabaseStatus status;
    private final Duration retryInterval;

    public DatabaseStarter(Runnable migrate, DatabaseStatus status, Duration retryInterval) {
        this.migrate = migrate;
        this.status = status;
        this.retryInterval = retryInterval;
    }

    public void start() {
        if (attempt()) {
            return;
        }
        log.warn("Database unavailable at startup ({}); starting anyway and retrying every {} s",
                status.lastError(), retryInterval.toSeconds());
        ScheduledExecutorService retries = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "database-retry");
            thread.setDaemon(true);
            return thread;
        });
        retries.scheduleWithFixedDelay(() -> {
            try {
                if (attempt()) {
                    log.info("Database reachable again: migrations applied, PromptBackup is ready");
                    retries.shutdown();
                }
            } catch (RuntimeException e) {
                log.error("Database migration failed; not retrying", e);
                status.markUnavailable("migration failed: " + e.getMessage());
                retries.shutdown();
            }
        }, retryInterval.toMillis(), retryInterval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** True when migrated; false on a connection failure; rethrows anything else. */
    private boolean attempt() {
        try {
            migrate.run();
            status.markReady();
            return true;
        } catch (RuntimeException e) {
            Throwable cause = connectionFailure(e);
            if (cause == null) {
                throw e;
            }
            status.markUnavailable(cause.getMessage());
            return false;
        }
    }

    /**
     * The connection-level cause, if any: SQLState class 08 (connection exception), 28 (authentication), 57P0x
     * (server shutting down / starting up), or a network exception.
     */
    static Throwable connectionFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                String state = sql.getSQLState();
                if (state.startsWith("08") || state.startsWith("28") || state.startsWith("57P0")) {
                    return t;
                }
            }
            if (t instanceof ConnectException || t instanceof NoRouteToHostException
                    || t instanceof UnknownHostException || t instanceof SocketTimeoutException
                    || (t instanceof IOException && t.getMessage() != null && t.getMessage().contains("Connection"))) {
                return t;
            }
        }
        return null;
    }
}
