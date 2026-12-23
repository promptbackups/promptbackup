package com.kvn.promptstore.secret;

import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.support.RestartLoop;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Checks the chats saved before the "Keys and passwords" check existed, restored from a backup, or checked by an older
 * {@link Secrets#VERSION}: batches for up to 3 seconds, then a pause, once the database is ready. When nothing is left,
 * each run is one indexed query that finds no rows.
 */
@Component
@ConditionalOnProperty(name = "promptstore.secrets.backfill", havingValue = "true", matchIfMissing = true)
class SecretBackfill {

    private static final Logger log = LoggerFactory.getLogger(SecretBackfill.class);
    /** The most chats in one batch; fewer when they hold more text than one batch may read (Batches.BYTES). */
    static final int BATCH = 200;
    private static final long BUDGET_NANOS = 3_000_000_000L;

    private final DatabaseStatus status;
    private final RestartLoop loop;
    private final SecretService secrets;

    SecretBackfill(DatabaseStatus status, SecretService secrets, RestartLoop loop) {
        this.status = status;
        this.secrets = secrets;
        this.loop = loop;
    }

    @Scheduled(initialDelayString = "${promptstore.secrets.backfill-initial-delay-ms:12000}",
            fixedDelayString = "${promptstore.secrets.backfill-delay-ms:5000}")
    void run() {
        if (!status.ready() || loop.paused()) { // paused: see RestartLoop
            return;
        }
        long start = System.nanoTime();
        int read = 0;
        try {
            int batch;
            do {
                batch = secrets.indexPending(BATCH);
                read += batch;
                // a batch may have fewer than BATCH chats (too big to share one) and more to read after it
            } while (batch > 0 && System.nanoTime() - start < BUDGET_NANOS);
        } catch (DataAccessException e) {
            log.warn("Checking chats for keys and passwords paused, will retry: {}", e.getMostSpecificCause().getMessage());
        }
        if (read > 0) {
            log.info("Checked {} chats for keys and passwords", read);
        }
    }
}
