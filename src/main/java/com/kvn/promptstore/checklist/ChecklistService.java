package com.kvn.promptstore.checklist;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.support.SearchTerms;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checklists: the to-do lists AI tools write in their answers, ticked off here. The answer's text is never changed: the
 * ticks are kept beside it, and each names its item by the item's words. Saving or editing an answer counts its items
 * in the same transaction; answers saved before checklists were counted, or restored from a backup, are counted by
 * {@link ChecklistBackfill}. Everything happens on this PC.
 */
@Service
public class ChecklistService {

    /** The most answers on one page of the list. */
    public static final int PAGE_MOST = 100;
    /** How much of the question the list shows. */
    static final int QUESTION_CHARS = 300;
    private static final TypeReference<List<ChecklistTick>> TICKS = new TypeReference<>() {
    };

    private final ChecklistRepository repository;
    private final JsonMapper json;

    ChecklistService(ChecklistRepository repository, JsonMapper json) {
        this.repository = repository;
        this.json = json;
    }

    /** Counts the answer's items again, keeping the ticks that still name one; part of saving or editing it. */
    @Transactional
    public void index(long promptId, String response) {
        repository.answer(promptId).ifPresent(answer -> {
            List<Checklists.Item> items = Checklists.read(response);
            List<ChecklistTick> kept = Checklists.carry(items, ticks(answer.ticks()),
                    Checklists.readInPart(response));
            repository.store(promptId, items.size(), Checklists.open(items, kept), json(kept), Checklists.VERSION);
        });
    }

    /**
     * Counts up to {@code limit} answers the current reader hasn't; one changed meanwhile is left to whoever changed
     * it.
     *
     * @return how many answers were looked at
     */
    @Transactional
    public int countPending(int limit) {
        List<ChecklistRepository.Answer> rows = repository.pending(Checklists.VERSION, limit);
        for (ChecklistRepository.Answer row : rows) {
            List<Checklists.Item> items = Checklists.read(row.response());
            List<ChecklistTick> kept = Checklists.carry(items, ticks(row.ticks()),
                    Checklists.readInPart(row.response()));
            int open = Checklists.open(items, kept);
            repository.storeIfUnchanged(row, items.size(), open, json(kept), Checklists.VERSION);
        }
        return rows.size();
    }

    /** The answer's checklist as it is now: none for an answer without one. */
    @Transactional(readOnly = true)
    public ChecklistView.Answer checklist(long id) {
        ChecklistRepository.Answer answer = repository.answer(id).orElseThrow(() -> notFound(id));
        List<ChecklistView.Item> items = items(Checklists.read(answer.response()), ticks(answer.ticks()));
        return new ChecklistView.Answer(id, items.size(), open(items), items);
    }

    /**
     * Ticks the item off ({@code done}) or unticks it. {@code key} must still name the item at {@code position} (the
     * answer may have been edited since its checklist was read). Not an edit of the chat.
     */
    @Transactional
    public ChecklistView.Ticked tick(long id, int position, String key, Boolean done) {
        return tick(id, position, key, done, null);
    }

    /**
     * The same, by the AI tool named {@code by} (null: by its user), which the item then shows. An AI tool's tick goes
     * through tick_checklist_item, after the chat was found readable for AI tools.
     */
    @Transactional
    public ChecklistView.Ticked tick(long id, int position, String key, Boolean done, String by) {
        if (key == null || key.isBlank()) {
            throw new BadRequestException("key is required: the item's key, as GET /api/prompts/" + id
                    + "/checklist gives it");
        }
        if (done == null) {
            throw new BadRequestException("done is required: true to tick the item off, false to untick it");
        }
        ChecklistRepository.Answer answer = repository.lock(id).orElseThrow(() -> notFound(id));
        List<Checklists.Item> items = Checklists.read(answer.response());
        if (position < 0 || position >= items.size()) {
            throw new NotFoundException("Chat #" + id + " has no checklist item " + position + " (it has "
                    + items.size() + ")");
        }
        if (!items.get(position).key().equals(key)) {
            throw new ConflictException("Item " + position + " of chat #" + id + " has other words now: the answer was"
                    + " edited. Read its checklist again");
        }
        List<ChecklistTick> ticks = Checklists.set(items, ticks(answer.ticks()), position, done, Instant.now(), by,
                Checklists.readInPart(answer.response()));
        int open = Checklists.open(items, ticks);
        repository.store(id, items.size(), open, json(ticks), Checklists.VERSION);
        ChecklistTick kept = Checklists.applied(items, ticks)[position];
        return new ChecklistView.Ticked(id, position, items.get(position).text(), done, open, items.size(),
                kept == null ? null : kept.by());
    }

    /**
     * The answers with a checklist ({@code state} "open", the default: only those with items left; "all": every one)
     * that have every word of {@code q} (in the question, the answer or the conversation's name), the newest first.
     */
    @Transactional(readOnly = true)
    public ChecklistView.Page list(String q, Long workspaceId, String state, int page, int size) {
        return list(q, workspaceId, state, page, size, false);
    }

    /**
     * The same; {@code forAiTools}: without the answers the user hid from AI tools (their workspace or their
     * conversation), as list_checklists gives them.
     */
    @Transactional(readOnly = true)
    public ChecklistView.Page list(String q, Long workspaceId, String state, int page, int size, boolean forAiTools) {
        if (size < 1 || size > PAGE_MOST) {
            throw new BadRequestException("size must be 1 to " + PAGE_MOST);
        }
        if (page < 0) {
            throw new BadRequestException("page must be 0 or more");
        }
        boolean open = state == null || state.isBlank() || "open".equals(state);
        if (!open && !"all".equals(state)) {
            throw new BadRequestException("state must be open (items left to do) or all, not \"" + state + "\"");
        }
        long start = System.nanoTime();
        List<String> terms = SearchTerms.of(q);
        long offset = (long) page * size;
        List<ChecklistView.Listed> items = new ArrayList<>();
        for (ChecklistRepository.Row row : repository.list(terms, workspaceId, open, size, offset, QUESTION_CHARS,
                forAiTools)) {
            items.add(listed(row));
        }
        long total = items.size() < size && (page == 0 || !items.isEmpty()) ? offset + items.size()
                : repository.count(terms, workspaceId, open, forAiTools);
        return new ChecklistView.Page(items, total, page, size, (System.nanoTime() - start) / 1_000_000);
    }

    /** One answer as the list shows it, with or without a checklist (list_checklists with its id). */
    @Transactional(readOnly = true)
    public ChecklistView.Listed listed(long id) {
        return listed(repository.row(id, QUESTION_CHARS).orElseThrow(() -> notFound(id)));
    }

    private ChecklistView.Listed listed(ChecklistRepository.Row row) {
        List<ChecklistView.Item> list = items(Checklists.read(row.response()), ticks(row.ticks()));
        return new ChecklistView.Listed(row.id(), row.workspaceId(), row.workspace(), row.question(),
                row.questionName(), row.conversationTitle(), row.model(), row.createdAt(), list.size(), open(list),
                list);
    }

    /** The sidebar's counts. */
    @Transactional(readOnly = true)
    public ChecklistView.Summary summary() {
        ChecklistRepository.Counts counts = repository.counts();
        return new ChecklistView.Summary(counts.open(), counts.answers(), counts.total(),
                repository.pendingCount(Checklists.VERSION));
    }

    /** The ticks kept in the column (null: none). */
    public List<ChecklistTick> ticks(String column) {
        return column == null || column.isBlank() ? List.of() : json.readValue(column, TICKS);
    }

    private String json(List<ChecklistTick> ticks) {
        return ticks.isEmpty() ? null : json.writeValueAsString(ticks);
    }

    private static List<ChecklistView.Item> items(List<Checklists.Item> items, List<ChecklistTick> ticks) {
        ChecklistTick[] applied = Checklists.applied(items, ticks);
        return items.stream().map(i -> {
            ChecklistTick tick = applied[i.position()];
            return new ChecklistView.Item(i.position(), i.text(), tick == null ? i.written() : tick.done(), i.key(),
                    tick == null ? null : tick.by(), tick == null ? null : tick.at());
        }).toList();
    }

    private static int open(List<ChecklistView.Item> items) {
        return (int) items.stream().filter(i -> !i.done()).count();
    }

    private static NotFoundException notFound(long id) {
        return new NotFoundException("Prompt #" + id + " doesn't exist; it may have been deleted");
    }
}
