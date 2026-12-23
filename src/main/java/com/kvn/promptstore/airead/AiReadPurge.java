package com.kvn.promptstore.airead;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.kvn.promptstore.database.DatabaseStatus;

/**
 * Keeps the list of what AI tools read to its last {@value AiReadService#KEEP_DAYS} days: a minute after the start,
 * then every hour. When nothing is that old, each run is one indexed query that finds nothing.
 */
@org.springframework.context.annotation.Profile("!cloud")
@Component
class AiReadPurge {

    private static final Logger log = LoggerFactory.getLogger(AiReadPurge.class);

    private final DatabaseStatus status;
    private final AiReadService reads;

    AiReadPurge(DatabaseStatus status, AiReadService reads) {
        this.status = status;
        this.reads = reads;
    }

    @Scheduled(initialDelayString = "${promptstore.ai-reads.purge-initial-delay-ms:60000}",
            fixedDelayString = "${promptstore.ai-reads.purge-delay-ms:3600000}")
    void run() {
        if (!status.ready()) {
            return;
        }
        try {
            int dropped = reads.prune();
            if (dropped > 0) {
                log.info("Dropped {} read(s) by AI tools from the list: older than {} days", dropped,
                        AiReadService.KEEP_DAYS);
            }
        } catch (DataAccessException e) {
            log.warn("Clearing old reads out of the list of what AI tools read failed, will retry: {}",
                    e.getMostSpecificCause().getMessage());
        }
    }
}
