package com.kvn.promptstore.tagging;

import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.note.NoteService;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.support.RestartLoop;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Adds automatic tags to prompts and notes saved before tagging existed, restored from a backup, or tagged by an
 * older {@link Tagging#VERSION}: a batch at a time in the background, once the database is ready. When nothing is
 * left, each run is one indexed query that finds no rows.
 */
@Component
@ConditionalOnProperty(name = "promptstore.tagging.backfill", havingValue = "true", matchIfMissing = true)
class TagBackfill {

    private static final Logger log = LoggerFactory.getLogger(TagBackfill.class);
    static final int BATCH = 100;

    private final DatabaseStatus status;
    private final RestartLoop loop;
    private final PromptService prompts;
    private final NoteService notes;

    TagBackfill(DatabaseStatus status, PromptService prompts, NoteService notes, RestartLoop loop) {
        this.status = status;
        this.prompts = prompts;
        this.notes = notes;
        this.loop = loop;
    }

    @Scheduled(initialDelayString = "${promptstore.tagging.backfill-initial-delay-ms:20000}",
            fixedDelayString = "${promptstore.tagging.backfill-delay-ms:15000}")
    void run() {
        if (!status.ready() || loop.paused()) { // paused: see RestartLoop
            return;
        }
        try {
            int promptCount = prompts.tagUntagged(BATCH);
            int noteCount = promptCount < BATCH ? notes.tagUntagged(BATCH) : 0;
            if (promptCount + noteCount > 0) {
                log.info("Added automatic tags to {} prompts and {} notes", promptCount, noteCount);
            }
        } catch (DataAccessException e) {
            log.warn("Automatic tagging paused, will retry: {}", e.getMostSpecificCause().getMessage());
        }
    }
}
