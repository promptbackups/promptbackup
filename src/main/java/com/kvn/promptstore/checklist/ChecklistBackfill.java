package com.kvn.promptstore.checklist;

import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.support.RestartLoop;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Counts the checklists of answers saved before checklists were counted, restored from a backup, or read by an older
 * {@link Checklists#VERSION}: batches for up to 3 seconds, then a pause, once the database is ready. When nothing is
 * left, each run is one indexed query that finds no rows.
 */
@Component
@ConditionalOnProperty(name = "promptstore.checklist.backfill", havingValue = "true", matchIfMissing = true)
class ChecklistBackfill {

    private static final Logger log = LoggerFactory.getLogger(ChecklistBackfill.class);
    /** The most chats in one batch; fewer when they hold more text than one batch may read (Batches.BYTES). */
    static final int BATCH = 200;
    private static final long BUDGET_NANOS = 3_000_000_000L;

    private final DatabaseStatus status;
    private final RestartLoop loop;
    private final ChecklistService checklists;

    ChecklistBackfill(DatabaseStatus status, ChecklistService checklists, RestartLoop loop) {
        this.status = status;
        this.checklists = checklists;
        this.loop = loop;
    }

    @Scheduled(initialDelayString = "${promptstore.checklist.backfill-initial-delay-ms:12000}",
            fixedDelayString = "${promptstore.checklist.backfill-delay-ms:5000}")
    void run() {
        if (!status.ready() || loop.paused()) { // paused: see RestartLoop
            return;
        }
        long start = System.nanoTime();
        int read = 0;
        try {
            int batch;
            do {
                batch = checklists.countPending(BATCH);
                read += batch;
                // a batch may have fewer than BATCH chats (too big to share one) and more to read after it
            } while (batch > 0 && System.nanoTime() - start < BUDGET_NANOS);
        } catch (DataAccessException e) {
            log.warn("Counting the checklists of answers paused, will retry: {}",
                    e.getMostSpecificCause().getMessage());
        }
        if (read > 0) {
            log.info("Counted the checklists of {} answers", read);
        }
    }
}
