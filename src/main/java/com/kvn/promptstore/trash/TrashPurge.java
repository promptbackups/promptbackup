package com.kvn.promptstore.trash;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.kvn.promptstore.database.DatabaseStatus;

/**
 * Deletes for good the chats that have been in Recently deleted for more than {@value TrashService#KEEP_DAYS} days: a
 * minute after the start, then every hour. When none is that old, each run is one indexed query that finds nothing.
 */
@org.springframework.context.annotation.Profile("!cloud")
@Component
class TrashPurge {

    private static final Logger log = LoggerFactory.getLogger(TrashPurge.class);

    private final DatabaseStatus status;
    private final TrashService trash;

    TrashPurge(DatabaseStatus status, TrashService trash) {
        this.status = status;
        this.trash = trash;
    }

    @Scheduled(initialDelayString = "${promptstore.trash.purge-initial-delay-ms:60000}",
            fixedDelayString = "${promptstore.trash.purge-delay-ms:3600000}")
    void run() {
        if (!status.ready()) {
            return;
        }
        try {
            int deleted = trash.purge();
            if (deleted > 0) {
                log.info("Deleted {} chat(s) for good: they were in Recently deleted for more than {} days", deleted,
                        TrashService.KEEP_DAYS);
            }
        } catch (DataAccessException e) {
            log.warn("Clearing old chats out of Recently deleted failed, will retry: {}",
                    e.getMostSpecificCause().getMessage());
        }
    }
}
