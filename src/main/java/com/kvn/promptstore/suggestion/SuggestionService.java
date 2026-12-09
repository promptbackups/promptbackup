package com.kvn.promptstore.suggestion;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
 * Changes an AI tool suggests for its user's chats: move chats to a workspace, name a conversation, delete chats. A
 * suggestion changes nothing. It waits under Suggestions until its user applies it, leaving out the chats they untick
 * (the change then happens as if they had made it in the app: a delete goes to Recently deleted), or dismisses it.
 * Either way it is gone after; the chats themselves are never touched by suggesting.
 */
@Service
public class SuggestionService {

    /** The most chats one suggestion names, as many as one move takes. */
    public static final int MAX_CHATS = PromptMover.MAX_CHATS;

    /** The most suggestions waiting at a time: past it, an AI tool is told to let its user review those first. */
    public static final int MOST_WAITING = 200;

    /** The most characters of why. */
    public static final int MAX_REASON = 1_000;

    /** The chats of a suggestion the list shows (applying it takes them all, but the ones left out). */
    public static final int CHATS_SHOWN = 100;

    /** The characters of each chat's question in the list. */
    static final int PREVIEW = 300;

    /** What a suggestion asks for. */
    enum Action {
        MOVE, RENAME, DELETE;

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
            throw new BadRequestException("The action must be move, rename or delete");
        }
    }

    /** A suggestion made, or the same one waiting already ({@code duplicate}); a rename's conversation's name now. */
    public record Created(long id, String action, int chats, String workspace, boolean newWorkspace, String title,
            String previousTitle, boolean duplicate) {
    }

    /** The suggestions waiting, in the order they came. */
    public record Page(List<Suggestion> items, long total) {
    }

    public record Summary(long count) {
    }

    /**
     * What applying did, so it can be undone: a move's result (with where each chat came from), the chats moved to
     * Recently deleted, or the conversation's new and previous names with the chat it was named through.
     */
    public record Applied(long id, String action, MoveResult move, List<Long> deleted, String title,
            String previousTitle, Long chatId) {
    }

    private final SuggestionRepository repository;
    private final PromptMover mover;
    private final PromptService prompts;
    private final WorkspaceService workspaces;
    private final AdvisoryLocks locks;

    SuggestionService(SuggestionRepository repository, PromptMover mover, PromptService prompts,
            WorkspaceService workspaces, AdvisoryLocks locks) {
        this.repository = repository;
        this.mover = mover;
        this.prompts = prompts;
        this.workspaces = workspaces;
        this.locks = locks;
    }

    /** Keeps the suggestion for its user to review; nothing else changes. Refuses one that cannot be done, saying why. */
    @Transactional
    public Created suggest(SuggestionRequest request) {
        return suggest(request, false);
    }

    /**
     * As {@link #suggest(SuggestionRequest)}; {@code aiTools}: one an AI tool makes, for which the chats of a workspace
     * hidden from it are not there.
     */
    @Transactional
    public Created suggest(SuggestionRequest request, boolean aiTools) {
        Action action = Action.of(request.action());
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
        String reason = clean(request.why());
        if (reason != null && reason.codePointCount(0, reason.length()) > MAX_REASON) {
            throw new BadRequestException(String.format(Locale.ROOT, "Keep why to %,d characters", MAX_REASON));
        }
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
            case DELETE -> {
                // the chats are all it needs
            }
        }
        locks.lock("suggestions");
        Optional<Long> same = repository.same(action.id(), ids, workspace, title);
        if (same.isPresent()) {
            return new Created(same.get(), action.id(), ids.size(), workspace, newWorkspace, title, previousTitle, true);
        }
        if (repository.count() >= MOST_WAITING) {
            throw new BadRequestException(MOST_WAITING + " suggestions are waiting for the user already: let them "
                    + "review those first");
        }
        long id = repository.insert(action.id(), ids, workspace, title, reason, source(request.source()));
        return new Created(id, action.id(), ids.size(), workspace, newWorkspace, title, previousTitle, false);
    }

    /** The suggestions waiting (with every word of {@code q} in their reason, workspace or name), oldest first. */
    @Transactional(readOnly = true)
    public Page list(String q) {
        List<SuggestionRepository.Row> rows = repository.list(SearchTerms.of(q));
        if (rows.isEmpty()) {
            return new Page(List.of(), 0);
        }
        SuggestionRepository.Chats chats = repository.chats(rows.stream().map(SuggestionRepository.Row::id).toList(),
                CHATS_SHOWN, PREVIEW);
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
            items.add(new Suggestion(row.id(), row.action(), row.workspace(), workspaceId, row.title(), previousTitle,
                    questions, row.reason(), row.source(), row.createdAt(), count, row.chatIds().size() - count,
                    chats.shown().getOrDefault(row.id(), List.of())));
        }
        return new Page(items, items.size());
    }

    @Transactional(readOnly = true)
    public Summary summary() {
        return new Summary(repository.count());
    }

    /**
     * Does what the suggestion asks, for its chats but the ones in {@code except}, then forgets it. A move makes a new
     * workspace if it must; a delete moves the chats to Recently deleted; a rename names the whole conversation.
     */
    @Transactional
    public Applied apply(long id, List<Long> except) {
        SuggestionRepository.Row row = repository.lock(id).orElseThrow(() -> new NotFoundException(
                "Suggestion #" + id + " is gone: it was applied or dismissed already"));
        Set<Long> left = except == null ? Set.of() : new HashSet<>(except.stream().filter(Objects::nonNull).toList());
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(row.chatIds()));
        ids.removeIf(left::contains);
        Action action = Action.of(row.action());
        Applied applied;
        if (action == Action.RENAME) {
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
