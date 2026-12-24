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
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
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
    private final AccountSchemas schemas;

    TenantJobs(JdbcClient jdbc, PromptService prompts, NoteService notes, CodeService code, SecretService secrets,
            ChecklistService checklists, TrashService trash, AiReadService reads, AttachmentService attachments,
            AccountSchemas schemas) {
        this.schemas = schemas;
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

    void run() {
        // prepared first: after an upgrade an account may not have asked for anything yet
        forEach(jdbc.sql("select id from cloud.account order by id").query(Long.class).list(), schemas::prepare, () -> {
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

    static void forEach(List<Long> accounts, LongConsumer first, Runnable work) {
        for (long id : accounts) {
            try {
                first.accept(id);
                Tenant.run(AccountSchemas.name(id), work);
            } catch (RuntimeException e) {
                log.warn("Background jobs failed for account {}", id, e);
            }
        }
    }
}
