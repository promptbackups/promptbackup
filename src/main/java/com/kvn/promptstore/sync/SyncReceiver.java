package com.kvn.promptstore.sync;

import com.kvn.promptstore.billing.Subscriptions;
import com.kvn.promptstore.cloud.Account;
import com.kvn.promptstore.cloud.AccountSchemas;
import com.kvn.promptstore.cloud.TokenService;
import com.kvn.promptstore.note.NoteInput;
import com.kvn.promptstore.note.NoteService;
import com.kvn.promptstore.prompt.BackupResult;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.secret.SaveRules;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.workspace.WorkspaceService;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The cloud's side of sync, inside the account of the token. It only ever changes or deletes rows carrying a sync id
 * the desktop sends, or rows it marked as its own ({@code sync_made}), so what was saved directly in the cloud is never
 * touched.
 */
@RestController
@RequestMapping("/api/sync")
@Profile("cloud")
class SyncReceiver {

    private static final Logger log = LoggerFactory.getLogger(SyncReceiver.class);
    private static final int MAX_ITEMS = 100;

    private final JdbcClient jdbc;
    private final PromptService prompts;
    private final NoteService notes;
    private final WorkspaceService workspaces;

    private final Subscriptions subscriptions;
    private final SaveRules rules;
    private final TransactionTemplate transactions;
    private final TokenService tokens;

    SyncReceiver(JdbcClient jdbc, PromptService prompts, NoteService notes, WorkspaceService workspaces,
            Subscriptions subscriptions, SaveRules rules, TransactionTemplate transactions, TokenService tokens) {
        this.tokens = tokens;
        this.transactions = transactions;
        this.rules = rules;
        this.subscriptions = subscriptions;
        this.jdbc = jdbc;
        this.prompts = prompts;
        this.notes = notes;
        this.workspaces = workspaces;
    }

    @PostMapping
    SyncResult receive(@RequestBody List<SyncItem> items, @RequestAttribute("promptstore.account") Account account) {
        // each item whole or not at all: saved without its sync id it would be saved a second time on the next run
        return each(items.stream().limit(MAX_ITEMS).toList(), SyncItem::id,
                item -> transactions.executeWithoutResult(tx -> {
                    requireSchemaOf(account);
                    if ("note".equals(item.kind())) {
                        note(item);
                    } else {
                        chat(item);
                    }
                    markMade();
                }));
    }

    @PostMapping("/bulk-delete")
    SyncResult delete(@RequestBody List<UUID> ids, @RequestAttribute("promptstore.account") Account account) {
        return each(ids.stream().limit(MAX_ITEMS).toList(), id -> id,
                id -> transactions.executeWithoutResult(tx -> {
                    requireSchemaOf(account);
                    find("prompt_entry", id).ifPresent(prompts::delete);
                    find("note", id).ifPresent(notes::delete);
                }));
    }

    /**
     * "Remove the cloud copy": the chats and notes sync made, whichever computer sent them, a batch at a time until
     * {@code done} is empty. The account's other computers are signed out first, or one with sync still on would put
     * back what is being removed.
     */
    @PostMapping("/remove-made")
    SyncResult removeMade(@RequestAttribute("promptstore.account") Account account,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        tokens.revokeOtherComputers(account.id(),
                authorization == null ? "" : authorization.substring(authorization.indexOf(' ') + 1).strip());
        return delete(jdbc.sql("""
                select sync_id from prompt_entry where sync_made
                union all select sync_id from note where sync_made
                limit ?""").param(MAX_ITEMS).query(UUID.class).list(), account);
    }

    /**
     * The last part of "Remove the cloud copy": the workspaces and notebooks sync made go too, once nothing is in
     * them. One that was renamed here, or given anything of its own, is the person's and stays.
     */
    @PostMapping("/remove-names")
    SyncResult removeNames(@RequestAttribute("promptstore.account") Account account) {
        transactions.executeWithoutResult(tx -> {
            requireSchemaOf(account);
            removeEmpty("notebook", """
                    t.note_order is null
                    and not exists (select 1 from note n where n.notebook_id = t.id)
                    and not exists (select 1 from saved_search s where s.notebook_id = t.id)""");
            removeEmpty("workspace", """
                    t.description is null and t.path is null and t.color is null and t.archived_at is null
                    and t.ai_hidden_at is null
                    and not exists (select 1 from prompt_entry p where p.workspace_id = t.id)
                    and not exists (select 1 from note n where n.workspace_id = t.id)
                    and not exists (select 1 from notebook b where b.workspace_id = t.id)
                    and not exists (select 1 from saved_search s where s.workspace_id = t.id)""");
        });
        return new SyncResult(List.of(), List.of());
    }

    /**
     * Locked first, so that a save under way into one of them is waited for, and the delete, a statement of its own,
     * sees what it put there: deleting a workspace takes everything in it with it.
     */
    private void removeEmpty(String table, String empty) {
        List<Long> made = jdbc.sql("select id from " + table + " where sync_created_as = name for update")
                .query(Long.class).list();
        if (!made.isEmpty()) {
            jdbc.sql("delete from " + table + " t where t.id in (:made) and " + empty).param("made", made).update();
        }
    }

    /** Notes which workspaces and notebooks were made for this item: {@code now()} is when its transaction began. */
    private void markMade() {
        jdbc.sql("update workspace set sync_created_as = name where created_at = now()").update();
        jdbc.sql("update notebook set sync_created_as = name where created_at = now()").update();
    }

    /**
     * The connection's search path is all that keeps accounts apart: a write checks, on the connection it writes with,
     * that it is in this account's schema.
     */
    private void requireSchemaOf(Account account) {
        String schema = jdbc.sql("select coalesce(current_schema(), '')").query(String.class).single();
        if (!AccountSchemas.name(account.id()).equals(schema)) {
            throw new IllegalStateException("Sync for account " + account.id() + " would write to schema " + schema);
        }
    }

    /** What a desktop shows beside its sync status. */
    public record PlanNotice(boolean paymentFailed, boolean room, String email) {
    }

    @GetMapping("/plan")
    PlanNotice plan(@RequestAttribute("promptstore.account") Account account) {
        return new PlanNotice(subscriptions.state(account.id()).paymentFailed(), rules.hasChatRoom(),
                account.email());
    }

    private static <T> SyncResult each(List<T> items, java.util.function.Function<T, UUID> id,
            java.util.function.Consumer<T> work) {
        List<UUID> done = new ArrayList<>();
        List<SyncResult.Failed> failed = new ArrayList<>();
        for (T item : items) {
            try {
                work.accept(item);
                done.add(id.apply(item));
            } catch (com.kvn.promptstore.web.PlanLimitException e) {
                failed.add(new SyncResult.Failed(id.apply(item), e.getMessage(),
                        com.kvn.promptstore.web.PlanLimitException.CODE));
            } catch (com.kvn.promptstore.web.BadRequestException e) {
                failed.add(new SyncResult.Failed(id.apply(item), e.getMessage()));
            } catch (RuntimeException e) {
                log.warn("Sync could not apply {}", id.apply(item), e);
                failed.add(new SyncResult.Failed(id.apply(item), "The cloud could not save one item."));
            }
        }
        return new SyncResult(done, failed);
    }

    private Optional<Long> find(String table, UUID id) {
        return jdbc.sql("select id from " + table + " where sync_id = ?").params(id).query(Long.class).optional();
    }

    private void chat(SyncItem item) {
        String response = item.response() == null ? "" : item.response();
        // without the name: saved with it, it would reach the chats of the conversation that have none, the cloud's
        // own among them. It is written to this chat only, below
        var input = new PromptInput(item.workspace(), null, item.prompt(), response, item.model(), item.source(),
                item.tags(), item.conversationId(), item.createdAt(), null, null);
        Optional<Long> here = find("prompt_entry", item.id());
        Optional<Long> twin = jdbc.sql("""
                select p.id from prompt_entry p join workspace w on w.id = p.workspace_id
                where lower(w.name) = lower(?) and p.content_hash = ?""")
                .params(item.workspace().strip(), Text.sha256(item.prompt(), response)).query(Long.class).optional();
        if (twin.isPresent() && !twin.equals(here)) {
            here.ifPresent(prompts::delete); // edited into a chat that is already there: ours would be its double
            return;
        }
        long id;
        if (here.isPresent()) {
            id = here.get();
            prompts.update(id, input);
        } else {
            BackupResult saved = prompts.backupFromSync(input);
            if (saved.duplicate()) {
                return; // there already, though the text only matches once saved: not sync's to claim
            }
            id = saved.id();
            jdbc.sql("update prompt_entry set sync_id = ?, sync_made = true where id = ?").params(item.id(), id)
                    .update();
        }
        jdbc.sql("update prompt_entry set conversation_title = ? where id = ?")
                .params(PromptService.cutConversationTitle(rules.clean(item.conversationTitle())), id)
                .update();
    }

    private void note(SyncItem item) {
        long workspace = workspaces.resolve(null, item.workspace(), null).id();
        var input = new NoteInput(null, workspace, item.notebook(), null, item.title(), item.content(), item.tags(),
                item.source(), item.model(), null, null);
        Optional<Long> here = find("note", item.id());
        if (here.isPresent()) {
            notes.update(here.get(), input);
            return;
        }
        long id = notes.create(input).id();
        jdbc.sql("update note set sync_id = ?, sync_made = true, "
                + "created_at = coalesce(cast(? as timestamptz), created_at) where id = ?")
                .params(item.id(), item.createdAt() == null ? null : item.createdAt().atOffset(ZoneOffset.UTC), id)
                .update();
    }
}
