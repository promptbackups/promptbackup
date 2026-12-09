package com.kvn.promptstore.suggestion;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.highlight.Highlight;
import com.kvn.promptstore.highlight.HighlightRequest;
import com.kvn.promptstore.highlight.HighlightService;
import com.kvn.promptstore.prompt.MoveResult;
import com.kvn.promptstore.prompt.PromptMover;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.support.AdvisoryLocks;
import com.kvn.promptstore.support.SearchTerms;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.NotFoundException;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;

/**
 * Changes an AI tool suggests for its user's chats: move chats to a workspace, name a conversation, delete chats, mark
 * a passage of a chat as a decision, an open question or a dead end, or say decisions, open questions or dead ends no
 * longer hold. A suggestion changes nothing. It waits under Suggestions until its user applies it, leaving out the
 * chats or marks they untick (the change then happens as if they had made it in the app: a delete goes to Recently
 * deleted), or dismisses it. Either way it is gone after; the chats themselves are never touched by suggesting.
 */
@Service
public class SuggestionService {

    /** The most chats one suggestion names, as many as one move takes. */
    public static final int MAX_CHATS = PromptMover.MAX_CHATS;

    /** The most marks one suggestion says no longer hold. */
    public static final int MAX_MARKS = 100;

    /** The most suggestions waiting at a time: past it, an AI tool is told to let its user review those first. */
    public static final int MOST_WAITING = 200;

    /** The most characters of why. */
    public static final int MAX_REASON = 1_000;

    /** The most characters of the words a suggested mark quotes: one passage, not a whole answer. */
    public static final int MAX_QUOTE = 2_000;

    /** The most characters of a suggested mark's note. */
    public static final int MAX_NOTE = 1_000;

    /** The chats of a suggestion the list shows (applying it takes them all, but the ones left out). */
    public static final int CHATS_SHOWN = 100;

    /** The characters of each chat's question in the list. */
    static final int PREVIEW = 300;

    /** The characters of each mark's words in the list of an outdated suggestion. */
    static final int MARK_SHOWN = 300;

    /** A kind of mark as a sentence names it: "marked as a decision already". */
    private static final Map<String, String> KIND_NAMES = Map.of("decision", "a decision", "question",
            "an open question", "dead_end", "a dead end");

    /** What a suggestion asks for. */
    enum Action {
        MOVE, RENAME, DELETE, MARK, OUTDATED;

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Action of(String text) {
            String clean = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
            for (Action action : values()) {
                if (action.id().equals(clean)) {
                    return action;
                }
            }
            throw new BadRequestException("The action must be move, rename, delete, mark or outdated");
        }
    }

    /**
     * A suggestion made, or the same one waiting already ({@code duplicate}); a rename's conversation's name now; a
     * mark's kind, the field its words were found in and the words; how many marks an outdated one names, and of
     * which kinds (in the kinds' order).
     */
    public record Created(long id, String action, int chats, String workspace, boolean newWorkspace, String title,
            String previousTitle, boolean duplicate, String kind, String field, String quote, int marks,
            Map<String, Integer> kinds) {

        Created(long id, String action, int chats, String workspace, boolean newWorkspace, String title,
                String previousTitle, boolean duplicate) {
            this(id, action, chats, workspace, newWorkspace, title, previousTitle, duplicate, null, null, null, 0,
                    Map.of());
        }
    }

    /** The suggestions waiting, in the order they came. */
    public record Page(List<Suggestion> items, long total) {
    }

    public record Summary(long count) {
    }

    /**
     * Where the words of a suggested mark are as the chat shows them (found by the page): the words, up to
     * {@value HighlightService#MAX_CONTEXT} characters before and after them, and where they start.
     */
    public record Anchor(String quote, String prefix, String suffix, Integer position) {
    }

    /**
     * What applying did, so it can be undone: a move's result (with where each chat came from), the chats moved to
     * Recently deleted, the conversation's new and previous names with the chat it was named through, the mark made
     * ({@code added}) or the highlight on those words that became the kind (its {@code previousKind}), or the marks
     * that no longer hold now ({@code marks}: those that held until then).
     */
    public record Applied(long id, String action, MoveResult move, List<Long> deleted, String title,
            String previousTitle, Long chatId, Long highlightId, Boolean added, String previousKind, List<Long> marks) {

        Applied(long id, String action, MoveResult move, List<Long> deleted, String title, String previousTitle,
                Long chatId) {
            this(id, action, move, deleted, title, previousTitle, chatId, null, null, null, null);
        }
    }

    private final SuggestionRepository repository;
    private final PromptMover mover;
    private final PromptService prompts;
    private final WorkspaceService workspaces;
    private final HighlightService highlights;
    private final AdvisoryLocks locks;

    SuggestionService(SuggestionRepository repository, PromptMover mover, PromptService prompts,
            WorkspaceService workspaces, HighlightService highlights, AdvisoryLocks locks) {
        this.repository = repository;
        this.mover = mover;
        this.prompts = prompts;
        this.workspaces = workspaces;
        this.highlights = highlights;
        this.locks = locks;
    }

    /** Keeps the suggestion for its user to review; nothing else changes. Refuses one that cannot be done, saying why. */
    @Transactional
    public Created suggest(SuggestionRequest request) {
        return suggest(request, false);
    }

    /**
     * As {@link #suggest(SuggestionRequest)}; {@code aiTools}: one an AI tool makes, for which the chats of a workspace
     * hidden from it (and their marks) are not there.
     */
    @Transactional
    public Created suggest(SuggestionRequest request, boolean aiTools) {
        Action action = Action.of(request.action());
        if (action == Action.MARK) {
            return suggestMark(request, aiTools);
        }
        if (action == Action.OUTDATED) {
            return suggestOutdated(request, aiTools);
        }
        List<Long> ids = request.ids() == null ? List.of()
                : request.ids().stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (ids.isEmpty()) {
            throw new BadRequestException("Give the ids of the chats, from search_prompts or list_conversations");
        }
        if (ids.size() > MAX_CHATS) {
            throw new BadRequestException(String.format(Locale.ROOT,
                    "A suggestion takes at most %,d chats: make several", MAX_CHATS));
        }
        List<Long> missing = repository.missing(ids, aiTools);
        if (!missing.isEmpty()) {
            throw new BadRequestException("There is no chat " + numbers(missing)
                    + ": take the ids from search_prompts or list_conversations");
        }
        String reason = reason(request);
        String workspace = null;
        String title = null;
        String previousTitle = null;
        boolean newWorkspace = false;
        switch (action) {
            case MOVE -> {
                if (request.workspace() == null || request.workspace().isBlank()) {
                    throw new BadRequestException("Say which workspace to move them to: its name (a new name makes a "
                            + "new workspace)");
                }
                workspace = WorkspaceService.requireName(request.workspace());
                Optional<Workspace> target = workspaces.findByName(workspace);
                if (target.isPresent()) {
                    workspace = target.get().name();
                    if (repository.allIn(ids, target.get().id())) {
                        throw new BadRequestException((ids.size() == 1 ? "It is" : "They are all") + " in “"
                                + workspace + "” already");
                    }
                } else {
                    newWorkspace = true;
                }
            }
            case RENAME -> {
                if (ids.size() != 1) {
                    throw new BadRequestException("A rename names one conversation: give one id of it (any of its "
                            + "chats)");
                }
                title = clean(request.name());
                if (title == null) {
                    throw new BadRequestException("Give the conversation's new name");
                }
                if (title.codePointCount(0, title.length()) > PromptService.MAX_CONVERSATION_TITLE) {
                    throw new BadRequestException("The name is too long: use at most "
                            + PromptService.MAX_CONVERSATION_TITLE + " characters");
                }
                SuggestionRepository.Conversation conversation = repository.conversationOf(ids.getFirst())
                        .orElseThrow();
                if (conversation.conversationId() == null) {
                    throw new BadRequestException("#" + ids.getFirst() + " was saved without a conversation, so it has "
                            + "no conversation to name");
                }
                if (title.equals(conversation.title())) {
                    throw new BadRequestException("The conversation is named “" + title + "” already");
                }
                previousTitle = conversation.title();
            }
            default -> {
                // a delete: the chats are all it needs
            }
        }
        locks.lock("suggestions");
        Optional<Long> same = repository.same(action.id(), ids, workspace, title, null, null, List.of());
        if (same.isPresent()) {
            return new Created(same.get(), action.id(), ids.size(), workspace, newWorkspace, title, previousTitle, true);
        }
        roomForOneMore();
        long id = repository.insert(action.id(), ids, workspace, title, reason, source(request.source()));
        return new Created(id, action.id(), ids.size(), workspace, newWorkspace, title, previousTitle, false);
    }

    /**
     * A mark: its words, found in the one chat named (in its answer, else its question) whatever markdown, white space
     * or case lies between them there, as a decision, an open question or a dead end, with an optional note. Words
     * marked as that kind already are refused.
     */
    private Created suggestMark(SuggestionRequest request, boolean aiTools) {
        List<Long> ids = request.ids() == null ? List.of()
                : request.ids().stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            throw new BadRequestException("Give the id of the chat with the words, from search_prompts or get_prompt");
        }
        if (ids.size() > 1) {
            throw new BadRequestException("A mark is in one chat: give its id alone");
        }
        String kind = request.kind() == null ? "" : request.kind().strip().toLowerCase(Locale.ROOT);
        if (!HighlightService.KINDS.contains(kind)) {
            throw new BadRequestException("Say what to mark it as: kind decision, question or dead_end");
        }
        String quote = request.quote();
        List<String> words = Words.of(quote);
        if (words.isEmpty()) {
            throw new BadRequestException("Give the words to mark: quote, copied from the chat's question or answer");
        }
        if (quote.codePointCount(0, quote.length()) > MAX_QUOTE) {
            throw new BadRequestException(String.format(Locale.ROOT, "Quote one passage: at most %,d characters",
                    MAX_QUOTE));
        }
        String note = clean(request.note());
        if (note != null && note.codePointCount(0, note.length()) > MAX_NOTE) {
            throw new BadRequestException(String.format(Locale.ROOT, "Keep the note to %,d characters", MAX_NOTE));
        }
        String reason = reason(request);
        long chat = ids.getFirst();
        if (!repository.missing(ids, aiTools).isEmpty()) {
            throw new BadRequestException("There is no chat #" + chat + ": take its id from search_prompts or "
                    + "get_prompt");
        }
        SuggestionRepository.Texts texts = repository.texts(chat);
        String field = Words.contain(Words.of(texts.response()), words) ? "response"
                : Words.contain(Words.of(texts.prompt()), words) ? "prompt" : null;
        if (field == null) {
            throw new BadRequestException("Those words are not in chat #" + chat + ": copy them from its question or "
                    + "answer");
        }
        for (Highlight h : highlights.ofChat(chat)) {
            if (kind.equals(h.kind()) && Words.of(h.quote()).equals(words)) {
                throw new BadRequestException("Those words are marked as " + KIND_NAMES.get(kind) + " already"
                        + (h.outdatedAt() == null ? ""
                                : ", one that no longer holds: the user can say it holds again"));
            }
        }
        locks.lock("suggestions");
        String action = Action.MARK.id();
        Optional<Long> same = repository.same(action, ids, null, null, kind, quote, List.of());
        if (same.isPresent()) {
            return new Created(same.get(), action, 1, null, false, null, null, true, kind, field, quote, 0, Map.of());
        }
        roomForOneMore();
        long id = repository.insert(action, ids, null, null, reason, source(request.source()), kind, field, quote, note,
                null);
        return new Created(id, action, 1, null, false, null, null, false, kind, field, quote, 0, Map.of());
    }

    /**
     * Decisions, open questions and dead ends that no longer hold: each must be there (for an AI tool: in a workspace
     * it may read) and not a plain highlight, and one at least must still hold.
     */
    private Created suggestOutdated(SuggestionRequest request, boolean aiTools) {
        List<Long> ids = request.marks() == null ? List.of()
                : request.marks().stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (ids.isEmpty()) {
            throw new BadRequestException("Give the ids of the marks that no longer hold, from search_highlights or a "
                    + "chat's marks");
        }
        if (ids.size() > MAX_MARKS) {
            throw new BadRequestException(String.format(Locale.ROOT,
                    "A suggestion takes at most %,d marks: make several", MAX_MARKS));
        }
        Map<Long, SuggestionRepository.MarkState> found = repository.markStates(ids, aiTools);
        List<Long> missing = ids.stream().filter(id -> !found.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            throw new BadRequestException("There is no mark " + numbers(missing)
                    + ": take the ids from search_highlights or a chat's marks");
        }
        List<Long> plain = ids.stream().filter(id -> found.get(id).kind() == null).toList();
        if (!plain.isEmpty()) {
            throw new BadRequestException(numbers(plain) + (plain.size() == 1 ? " is a plain highlight"
                    : " are plain highlights") + ": only a decision, an open question or a dead end can stop holding");
        }
        if (found.values().stream().noneMatch(SuggestionRepository.MarkState::holds)) {
            throw new BadRequestException(ids.size() == 1 ? "It no longer holds already"
                    : "They no longer hold already");
        }
        String reason = reason(request);
        Map<String, Integer> kinds = new LinkedHashMap<>();
        for (String kind : HighlightService.KINDS) {
            int n = (int) found.values().stream().filter(m -> kind.equals(m.kind())).count();
            if (n > 0) {
                kinds.put(kind, n);
            }
        }
        List<Long> chats = found.values().stream().map(SuggestionRepository.MarkState::promptId).distinct().sorted()
                .toList();
        locks.lock("suggestions");
        String action = Action.OUTDATED.id();
        Optional<Long> same = repository.same(action, chats, null, null, null, null, ids);
        if (same.isPresent()) {
            return new Created(same.get(), action, chats.size(), null, false, null, null, true, null, null, null,
                    ids.size(), kinds);
        }
        roomForOneMore();
        long id = repository.insert(action, chats, null, null, reason, source(request.source()), null, null, null, null,
                ids);
        return new Created(id, action, chats.size(), null, false, null, null, false, null, null, null, ids.size(),
                kinds);
    }

    /** Past {@value #MOST_WAITING} suggestions waiting, an AI tool is told to let its user review those first. */
    private void roomForOneMore() {
        if (repository.count() >= MOST_WAITING) {
            throw new BadRequestException(MOST_WAITING + " suggestions are waiting for the user already: let them "
                    + "review those first");
        }
    }

    /** The suggestions waiting (with every word of {@code q} in their reason, workspace or name), oldest first. */
    @Transactional(readOnly = true)
    public Page list(String q) {
        List<SuggestionRepository.Row> rows = repository.list(SearchTerms.of(q));
        if (rows.isEmpty()) {
            return new Page(List.of(), 0);
        }
        List<Long> ids = rows.stream().map(SuggestionRepository.Row::id).toList();
        SuggestionRepository.Chats chats = repository.chats(ids, CHATS_SHOWN, PREVIEW);
        Map<Long, List<Suggestion.Mark>> marks = rows.stream().anyMatch(r -> Action.OUTDATED.id().equals(r.action()))
                ? repository.marks(ids, PREVIEW, MARK_SHOWN) : Map.of();
        Map<String, Workspace> targets = new HashMap<>();
        List<Suggestion> items = new ArrayList<>();
        for (SuggestionRepository.Row row : rows) {
            Long workspaceId = null;
            String previousTitle = null;
            Integer questions = null;
            if (row.workspace() != null) {
                Workspace target = targets.computeIfAbsent(row.workspace().toLowerCase(Locale.ROOT),
                        k -> workspaces.findByName(row.workspace()).orElse(null));
                workspaceId = target == null ? null : target.id();
            }
            if (Action.RENAME.id().equals(row.action())) {
                Optional<SuggestionRepository.Conversation> conversation =
                        repository.conversationOf(row.chatIds().getFirst());
                previousTitle = conversation.map(SuggestionRepository.Conversation::title).orElse(null);
                questions = conversation.map(SuggestionRepository.Conversation::questions).orElse(0);
            }
            int count = chats.present().getOrDefault(row.id(), 0);
            int missing = row.chatIds().size() - count;
            List<Suggestion.Mark> of = null;
            if (Action.OUTDATED.id().equals(row.action())) {
                of = marks.getOrDefault(row.id(), List.of());
                count = (int) of.stream().filter(m -> m.outdatedAt() == null).count();
                missing = row.markIds().size() - of.size();
            }
            items.add(new Suggestion(row.id(), row.action(), row.workspace(), workspaceId, row.title(), previousTitle,
                    questions, row.reason(), row.source(), row.createdAt(), count, missing,
                    chats.shown().getOrDefault(row.id(), List.of()), row.kind(), row.field(), row.quote(), row.note(),
                    of));
        }
        return new Page(items, items.size());
    }

    @Transactional(readOnly = true)
    public Summary summary() {
        return new Summary(repository.count());
    }

    /** As {@link #apply(long, List, Anchor)}, for a suggestion that is not a mark. */
    @Transactional
    public Applied apply(long id, List<Long> except) {
        return apply(id, except, null);
    }

    /**
     * Does what the suggestion asks, for its chats (or marks) but the ones in {@code except}, then forgets it. A move
     * makes a new workspace if it must; a delete moves the chats to Recently deleted; a rename names the whole
     * conversation; a mark marks its words where the page found them as the chat shows them ({@code anchor}); an
     * outdated one says its marks that still held no longer hold.
     */
    @Transactional
    public Applied apply(long id, List<Long> except, Anchor anchor) {
        SuggestionRepository.Row row = repository.lock(id).orElseThrow(() -> new NotFoundException(
                "Suggestion #" + id + " is gone: it was applied or dismissed already"));
        Set<Long> left = except == null ? Set.of() : new HashSet<>(except.stream().filter(Objects::nonNull).toList());
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(row.chatIds()));
        ids.removeIf(left::contains);
        Action action = Action.of(row.action());
        Applied applied;
        if (action == Action.MARK) {
            applied = applyMark(row, anchor);
        } else if (action == Action.OUTDATED) {
            List<Long> marks = new ArrayList<>(new LinkedHashSet<>(row.markIds()));
            marks.removeIf(left::contains);
            if (marks.isEmpty()) {
                throw new BadRequestException("Tick at least one mark to apply it to");
            }
            applied = new Applied(id, action.id(), null, null, null, null, null, null, null, null,
                    highlights.noLongerHold(marks));
        } else if (action == Action.RENAME) {
            long chat = row.chatIds().getFirst();
            SuggestionRepository.Conversation conversation = repository.conversationOf(chat).orElseThrow(
                    () -> new BadRequestException("The conversation was deleted meanwhile: dismiss the suggestion"));
            PromptService.ConversationTitle named = prompts.renameConversation(chat, row.title());
            applied = new Applied(id, action.id(), null, null, named.title(), conversation.title(), chat);
        } else {
            if (ids.isEmpty()) {
                throw new BadRequestException("Tick at least one chat to apply it to");
            }
            if (action == Action.MOVE) {
                applied = new Applied(id, action.id(), mover.move(ids, null, row.workspace(), false), null, null, null,
                        null);
            } else {
                List<Long> there = repository.existing(ids);
                prompts.bulkDelete(there);
                applied = new Applied(id, action.id(), null, there, null, null, null);
            }
        }
        repository.delete(List.of(id));
        return applied;
    }

    /**
     * Marks the suggested words where the page found them: a new mark with the suggested note, or, when those very
     * words are highlighted already, that highlight becomes the kind (its note stays), so they aren't marked twice.
     */
    private Applied applyMark(SuggestionRepository.Row row, Anchor anchor) {
        long chat = row.chatIds().getFirst();
        if (repository.existing(List.of(chat)).isEmpty()) {
            throw new BadRequestException("The chat was deleted meanwhile: dismiss the suggestion");
        }
        if (anchor == null || anchor.quote() == null || anchor.position() == null) {
            throw new BadRequestException("Say where the words are as the chat shows them: anchor (quote, prefix, "
                    + "suffix, position)");
        }
        if (!Words.of(anchor.quote()).equals(Words.of(row.quote()))) {
            throw new BadRequestException("Those aren't the words suggested: mark them as the chat shows them");
        }
        Optional<Highlight> there = highlights.ofChat(chat).stream().filter(h -> h.field().equals(row.field())
                && h.position() == anchor.position() && h.quote().equals(anchor.quote())).findFirst();
        if (there.isPresent()) {
            Highlight h = there.get();
            if (!row.kind().equals(h.kind())) {
                highlights.changeKind(h.id(), row.kind());
            }
            return new Applied(row.id(), row.action(), null, null, null, null, chat, h.id(), false, h.kind(), null);
        }
        Highlight made = highlights.add(chat, new HighlightRequest(row.field(), anchor.quote(), anchor.prefix(),
                anchor.suffix(), anchor.position(), row.note(), row.kind()));
        return new Applied(row.id(), row.action(), null, null, null, null, chat, made.id(), true, null, null);
    }

    /** Forgets the suggestion; the chats stay as they are. One that is gone already is fine. */
    @Transactional
    public void dismiss(long id) {
        repository.delete(List.of(id));
    }

    /** Forgets these suggestions; how many there were. */
    @Transactional
    public int dismiss(List<Long> ids) {
        List<Long> clean = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        return clean.isEmpty() ? 0 : repository.delete(clean);
    }

    /** Why, in the AI tool's words: stripped, null when blank; too long is refused. */
    private static String reason(SuggestionRequest request) {
        String reason = clean(request.why());
        if (reason != null && reason.codePointCount(0, reason.length()) > MAX_REASON) {
            throw new BadRequestException(String.format(Locale.ROOT, "Keep why to %,d characters", MAX_REASON));
        }
        return reason;
    }

    /** "#3", "#3 or #4", "#3, #4, #5, #6, #7 or 2 more". */
    private static String numbers(List<Long> ids) {
        List<String> shown = ids.stream().limit(5).map(id -> "#" + id).toList();
        if (ids.size() > shown.size()) {
            return String.join(", ", shown) + " or " + (ids.size() - shown.size()) + " more";
        }
        return shown.size() == 1 ? shown.getFirst()
                : String.join(", ", shown.subList(0, shown.size() - 1)) + " or " + shown.getLast();
    }

    /** Stripped; null when blank. */
    private static String clean(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    /** The AI tool's id as a chat's source holds it: at most 64 characters. */
    private static String source(String source) {
        String clean = clean(source);
        return clean == null || clean.length() <= 64 ? clean : clean.substring(0, 64);
    }
}
