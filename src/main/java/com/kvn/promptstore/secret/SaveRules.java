package com.kvn.promptstore.secret;

import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.PlanLimitException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What happens to text before it is stored. The desktop edition keeps it word for word and has no limit; the cloud
 * edition takes keys and passwords out and stops at the limits of the account's plan.
 */
@Component
public class SaveRules {

    private final boolean redact;
    private final long maxBytes;
    private final JdbcClient jdbc;
    private final ObjectProvider<AccountLimits> plans;

    SaveRules(@Value("${promptstore.secrets.redact-on-save:false}") boolean redact,
            @Value("${promptstore.storage.max-bytes:0}") long maxBytes, JdbcClient jdbc,
            ObjectProvider<AccountLimits> plans) {
        this.redact = redact;
        this.maxBytes = maxBytes;
        this.jdbc = jdbc;
        this.plans = plans;
    }

    /** The limits of the account at work: the edition's own, or else the storage setting (0: none). */
    public AccountLimits.Limits limits() {
        AccountLimits plan = plans.getIfAvailable();
        return plan == null ? new AccountLimits.Limits(0, maxBytes, "") : plan.current();
    }

    /** The text with each key or password replaced by its note, or unchanged when redaction is off. */
    public String clean(String text) {
        return redact ? Secrets.redact(text) : text;
    }

    /** Refuses a new save once the account holds its limit. */
    public void requireRoom() {
        requireRoom(0);
    }

    /** Refuses when what is stored plus {@code incoming} bytes would pass the limit. */
    public void requireRoom(long incoming) {
        AccountLimits.Limits limits = limits();
        if (limits.maxBytes() <= 0) {
            return;
        }
        if (storedBytes() + Math.max(0, incoming) >= limits.maxBytes()) {
            // said in the cloud and, through sync, on the desktop: it must be clear which copies to delete
            throw new BadRequestException("Your storage is full (" + limits.maxBytes() / (1024 * 1024)
                    + " MB). In your cloud account, delete some chats and empty Recently deleted, then try again."
                    + limits.upgrade());
        }
    }

    /** Text and file sizes as stored; octet_length reads the size without unpacking the text. */
    public long storedBytes() {
        return jdbc.sql("""
                select (select coalesce(sum(octet_length(prompt) + octet_length(response)), 0) from prompt_entry)
                     + (select coalesce(sum(octet_length(content)), 0) from note)
                     + (select coalesce(sum(size_bytes), 0) from attachment)
                     + (select coalesce(sum(octet_length(prompt) + octet_length(response)), 0) from deleted_chat)""")
                .query(Long.class).single();
    }

    /**
     * Called after a new chat is inserted, in its transaction: throwing takes it back. Saves at once of the same
     * account wait for each other here, so together they can't pass the limit.
     */
    public void requireChatRoom() {
        AccountLimits.Limits limits = limits();
        if (limits.maxChats() <= 0) {
            return;
        }
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended('pb-plan:' || current_schema(), 0))")
                .query((rs, n) -> 0).single();
        if (storedChats() > limits.maxChats()) {
            throw new PlanLimitException("Your free plan holds " + limits.maxChats() + " chats, counting Recently "
                    + "deleted, so this one wasn't saved. Your saved chats stay: you can read, search, edit, delete "
                    + "and download them. To make room, delete chats in your cloud account and empty Recently deleted "
                    + "there." + limits.upgrade());
        }
    }

    /** Whether a new chat would be taken: always, when the plan has no chat limit. */
    public boolean hasChatRoom() {
        long most = limits().maxChats();
        return most <= 0 || storedChats() < most;
    }

    /** Chats held, those in Recently deleted too: they can all come back. */
    public long storedChats() {
        return jdbc.sql("select (select count(*) from prompt_entry) + (select count(*) from deleted_chat)")
                .query(Long.class).single();
    }
}
