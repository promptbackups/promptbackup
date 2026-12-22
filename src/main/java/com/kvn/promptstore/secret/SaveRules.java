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
        StringBuilder clean = new StringBuilder(text.length());
        int at = 0;
        for (Secrets.Finding f : found) {
            clean.append(text, at, f.start()).append(Secrets.replacement(f.kind()));
            at = f.end();
        }
        return clean.append(text, at, text.length()).toString();
    }

    /** Refuses a new save once the account holds its limit. */
    public void requireRoom() {
        requireRoom(0);
    }

    /** Refuses when what is stored plus {@code incoming} bytes would pass the limit. */
    public void requireRoom(long incoming) {
        if (maxBytes <= 0) {
            return;
        }
        // text and file sizes as stored; octet_length reads the size without unpacking the text
        long used = jdbc.sql("""
                select (select coalesce(sum(octet_length(prompt) + octet_length(response)), 0) from prompt_entry)
                     + (select coalesce(sum(octet_length(content)), 0) from note)
                     + (select coalesce(sum(size_bytes), 0) from attachment)
                     + (select coalesce(sum(octet_length(prompt) + octet_length(response)), 0) from deleted_chat)""").query(Long.class).single();
        if (used + Math.max(0, incoming) >= maxBytes) {
            throw new BadRequestException("Your storage is full (" + maxBytes / (1024 * 1024)
                    + " MB). Delete some chats, or empty Recently deleted, and try again.");
        }
    }
}
