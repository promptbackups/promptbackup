package com.kvn.promptstore.cloud;

import com.kvn.promptstore.airead.AiReadService;
import com.kvn.promptstore.attachment.AttachmentService;
import com.kvn.promptstore.checklist.ChecklistService;
import com.kvn.promptstore.code.CodeService;
import com.kvn.promptstore.note.NoteService;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.secret.SecretService;
import com.kvn.promptstore.trash.TrashService;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The desktop's background jobs, run once for every account: the housekeeping and catching up after an update. */
@Component
@Profile("cloud")
class TenantJobs {

    private static final Logger log = LoggerFactory.getLogger(TenantJobs.class);
    private static final int BATCH = 200;

    private final JdbcClient jdbc;
    private final PromptService prompts;
    private final NoteService notes;
    private final CodeService code;
    private final SecretService secrets;
    private final ChecklistService checklists;
    private final TrashService trash;
    private final AiReadService reads;
    private final AttachmentService attachments;

    TenantJobs(JdbcClient jdbc, PromptService prompts, NoteService notes, CodeService code, SecretService secrets,
            ChecklistService checklists, TrashService trash, AiReadService reads, AttachmentService attachments) {
        this.jdbc = jdbc;
        this.prompts = prompts;
        this.notes = notes;
        this.code = code;
        this.secrets = secrets;
        this.checklists = checklists;
        this.trash = trash;
        this.reads = reads;
        this.attachments = attachments;
    }

    @Scheduled(initialDelayString = "${promptstore.cloud.jobs-initial-delay-ms:120000}",
            fixedDelayString = "${promptstore.cloud.jobs-delay-ms:3600000}")
    void run() {
        forEach(jdbc.sql("select id from cloud.account order by id").query(Long.class).list(), () -> {
            trash.purge();
            reads.prune();
            attachments.deleteUnreferenced();
            prompts.tagUntagged(BATCH);
            notes.tagUntagged(BATCH);
            code.indexPending(BATCH);
            secrets.indexPending(BATCH);
            checklists.countPending(BATCH);
        });
    }

    static void forEach(List<Long> accounts, Runnable work) {
        for (long id : accounts) {
            try {
                Tenant.run(AccountSchemas.name(id), work);
            } catch (RuntimeException e) {
                log.warn("Background jobs failed for account {}", id, e);
            }
        }
    }
}
