package com.kvn.promptstore.prompt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.support.AdvisoryLocks;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;

/**
 * Moves chats to another workspace in one go: the selected ones, or a whole conversation. A moved chat changes
 * nothing but its workspace, so it keeps its id, times, star, tags, highlights, code blocks and findings, and the notes
 * made from it still point at it. A workspace never holds the same question and answer twice: a chat whose twin is
 * already there stays where it is (and of several twins moved at once, the oldest goes).
 */
@Service
public class PromptMover {

    /** The most chats one move is given (a page of results holds 20). */
    public static final int MAX_CHATS = 1000;

    /** The most chats a move takes with their conversations (or sessions). */
    public static final int MAX_WITH_THREADS = 10_000;

    private static final String MOVE = """
            with picked as (
                select distinct on (p.content_hash) p.id, p.workspace_id
                from prompt_entry p
                where p.id = any(:ids::bigint[]) and p.workspace_id <> :target
                  and not exists (select 1 from prompt_entry t
                                  where t.workspace_id = :target and t.content_hash = p.content_hash)
                order by p.content_hash, p.id)
            update prompt_entry p set workspace_id = :target
            from picked where p.id = picked.id
            returning p.id, picked.workspace_id""";

    private record Place(long id, long workspaceId) {
    }

    private final JdbcClient jdbc;
    private final PromptRepository prompts;
    private final WorkspaceService workspaces;
    private final AdvisoryLocks locks;

    PromptMover(JdbcClient jdbc, PromptRepository prompts, WorkspaceService workspaces, AdvisoryLocks locks) {
        this.jdbc = jdbc;
        this.prompts = prompts;
        this.workspaces = workspaces;
        this.locks = locks;
    }

    /**
     * Moves {@code ids} to the workspace with this id, or with this name (made on first use, as a backup would); with
     * {@code wholeThread}, each with the rest of its conversation (or session), however long.
     */
    @Transactional
    public MoveResult move(List<Long> ids, Long workspaceId, String workspace, boolean wholeThread) {
        List<Long> wanted = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        if (wanted.isEmpty()) {
            throw new BadRequestException("Pick at least one chat to move");
        }
        if (wanted.size() > MAX_CHATS) {
            throw new BadRequestException(String.format(Locale.ROOT,
                    "A move takes at most %,d chats at a time; move the rest in a second go", MAX_CHATS));
        }
        if (workspaceId == null && (workspace == null || workspace.isBlank())) {
            throw new BadRequestException("Say which workspace to move the chats to: its name, or its id");
        }
        if (wholeThread) {
            wanted = withThreads(wanted);
        }
        Workspace target = workspaces.resolve(workspaceId, workspace, null);
        Long[] asked = wanted.toArray(Long[]::new);
        // the chats of the workspace they go to and of the ones they leave, held before any of them moves: a save of
        // the same chat into it waits, so the two never both put it there; a restore into any of them is waited for
        // (one lock per workspace, not per chat: PostgreSQL's lock table holds a few thousand, see AdvisoryLocks).
        // Read again once held: a chat another writer took elsewhere meanwhile is held where it is now (once its
        // workspace is held, it stays there)
        Set<Long> held = new HashSet<>();
        List<Long> places = new ArrayList<>(workspacesOf(asked));
        places.add(target.id());
        while (!held.containsAll(places)) {
            held.addAll(places);
            locks.chatsOf(held);
            places = workspacesOf(asked);
        }
        Map<Long, Long> from = places(jdbc.sql(MOVE).param("ids", asked).param("target", target.id()));
        Map<Long, Long> now = places(jdbc.sql("select id, workspace_id from prompt_entry where id = any(?::bigint[])")
                .param(asked));
        List<MoveResult.Moved> moved = new ArrayList<>();
        List<Long> alreadyThere = new ArrayList<>();
        List<Long> duplicates = new ArrayList<>();
        List<Long> missing = new ArrayList<>();
        for (long id : wanted) {
            Long was = from.get(id);
            Long is = now.get(id);
            if (was != null) {
                moved.add(new MoveResult.Moved(id, was));
            } else if (is == null) {
                missing.add(id);
            } else if (is == target.id()) {
                alreadyThere.add(id);
            } else {
                duplicates.add(id);
            }
        }
        return new MoveResult(target.id(), target.name(), moved, alreadyThere, duplicates, missing);
    }

    /** The workspaces these chats are in. */
    private List<Long> workspacesOf(Long[] ids) {
        return jdbc.sql("select distinct workspace_id from prompt_entry where id = any(?::bigint[])").param(ids)
                .query(Long.class).list();
    }

    /** The chats with the rest of their threads, in thread order (a chat that doesn't exist stays, to be reported). */
    private List<Long> withThreads(List<Long> ids) {
        Set<Long> all = new LinkedHashSet<>();
        for (long id : ids) {
            List<Long> thread = prompts.threadIds(id);
            all.addAll(thread.isEmpty() ? List.of(id) : thread);
            if (all.size() > MAX_WITH_THREADS) {
                throw new BadRequestException(String.format(Locale.ROOT,
                        "That is more than %,d chats with their conversations: select fewer chats, or move them"
                                + " without the rest of their conversations", MAX_WITH_THREADS));
            }
        }
        return List.copyOf(all);
    }

    /** id → workspace id, from a statement that returns those two columns. */
    private static Map<Long, Long> places(JdbcClient.StatementSpec statement) {
        return statement.query((rs, n) -> new Place(rs.getLong(1), rs.getLong(2))).list().stream()
                .collect(Collectors.toMap(Place::id, Place::workspaceId));
    }
}
