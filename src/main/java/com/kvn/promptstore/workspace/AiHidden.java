package com.kvn.promptstore.workspace;

import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The workspaces the user hid from AI tools ({@code workspace.ai_hidden_at}). For the AI tools connected over MCP
 * nothing in them is there: the searches leave them out ({@link #readable}) and a chat or note of theirs asked for by
 * its id is missing, with the words a missing one gets. Saving to them still works, and the app shows them as before.
 */
@Component
public class AiHidden {

    private static final Pattern ALIAS = Pattern.compile("[a-z]{1,3}");

    private final JdbcClient jdbc;

    AiHidden(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The SQL condition that keeps the rows an AI tool may read: those whose workspace the user didn't hide from AI
     * tools. {@code alias} is the query's alias of a table with a {@code workspace_id} column (a fixed name, never
     * input).
     */
    public static String readable(String alias) {
        if (!ALIAS.matcher(alias).matches()) {
            throw new IllegalArgumentException("not a table alias: " + alias);
        }
        return "not exists (select 1 from workspace aiw where aiw.id = " + alias
                + ".workspace_id and aiw.ai_hidden_at is not null)";
    }

    /**
     * The SQL condition that keeps the chats an AI tool may read: {@link #readable} for their workspace, and not
     * hidden themselves (their conversation hidden from AI tools: {@code prompt_entry.ai_hidden_at}). {@code alias}
     * is the query's alias of {@code prompt_entry}.
     */
    public static String readableChat(String alias) {
        return readable(alias) + " and " + alias + ".ai_hidden_at is null";
    }

    /**
     * Whether this chat is hidden from AI tools: its conversation, or its workspace (false for one that doesn't
     * exist).
     */
    public boolean chat(long id) {
        return jdbc.sql("select exists (select 1 from prompt_entry p join workspace w on w.id = p.workspace_id"
                + " where p.id = ? and (p.ai_hidden_at is not null or w.ai_hidden_at is not null))").param(id)
                .query(Boolean.class).single();
    }

    /** Of these chats, the ones hidden from AI tools (their conversation, or their workspace). */
    public Set<Long> chats(java.util.Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("select p.id from prompt_entry p join workspace w on w.id = p.workspace_id"
                + " where p.id = any(?::bigint[]) and (p.ai_hidden_at is not null or w.ai_hidden_at is not null)")
                .param(ids.toArray(Long[]::new)).query(Long.class).list());
    }

    /** Whether this note is in a workspace hidden from AI tools (false for one that doesn't exist). */
    public boolean note(long id) {
        return jdbc.sql("select exists (select 1 from note n join workspace w on w.id = n.workspace_id"
                + " where n.id = ? and w.ai_hidden_at is not null)").param(id).query(Boolean.class).single();
    }

    /** The ids of the workspaces hidden from AI tools. */
    public Set<Long> workspaces() {
        return Set.copyOf(jdbc.sql("select id from workspace where ai_hidden_at is not null").query(Long.class).list());
    }
}
