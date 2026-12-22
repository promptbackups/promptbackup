package com.kvn.promptstore.secret;

import com.kvn.promptstore.web.BadRequestException;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What happens to text before it is stored. The desktop edition keeps it word for word and has no limit; the cloud
 * edition takes keys and passwords out and stops at the account's storage limit.
 */
@Component
public class SaveRules {

    private final boolean redact;
    private final long maxBytes;
    private final JdbcClient jdbc;

    SaveRules(@Value("${promptstore.secrets.redact-on-save:false}") boolean redact,
            @Value("${promptstore.storage.max-bytes:0}") long maxBytes, JdbcClient jdbc) {
        this.redact = redact;
        this.maxBytes = maxBytes;
        this.jdbc = jdbc;
    }

    /** The text with each key or password replaced by its note, or unchanged when redaction is off. */
    public String clean(String text) {
        if (!redact) {
            return text;
        }
        List<Secrets.Finding> found = Secrets.find(text);
        if (found.isEmpty()) {
            return text;
        }
        StringBuilder clean = new StringBuilder(text);
        for (Secrets.Finding f : found.reversed()) {
            clean.replace(f.start(), f.end(), Secrets.replacement(f.kind()));
        }
        return clean.toString();
    }

    /** Refuses a new save once the account's own schema has reached its limit. */
    public void requireRoom() {
        if (maxBytes <= 0) {
            return;
        }
        long used = jdbc.sql("""
                select coalesce(sum(pg_total_relation_size(c.oid)), 0) from pg_class c
                join pg_namespace n on n.oid = c.relnamespace
                where n.nspname = current_schema() and c.relkind = 'r'""").query(Long.class).single();
        if (used >= maxBytes) {
            throw new BadRequestException("Your storage is full (" + maxBytes / (1024 * 1024)
                    + " MB). Delete some chats, or empty Recently deleted, and try again.");
        }
    }
}
