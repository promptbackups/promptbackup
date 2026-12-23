package com.kvn.promptstore.note;

import com.kvn.promptstore.secret.SaveRules;
import com.kvn.promptstore.tagging.Tagging;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.notebook.NoteOrder;
import com.kvn.promptstore.notebook.Notebook;
import com.kvn.promptstore.notebook.NotebookService;
import com.kvn.promptstore.prompt.AiPinsChanged;
import com.kvn.promptstore.prompt.Facets;
import com.kvn.promptstore.prompt.PromptEntry;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.search.PageResult;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.search.SearchMode;
import com.kvn.promptstore.search.SearchScope;
import com.kvn.promptstore.search.SearchTarget;
import com.kvn.promptstore.search.TextSearchSql;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.NotFoundException;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;

/** Curated notes in workspace notebooks. Content and source prompt are stored verbatim. */
@Service
public class NoteService {

    private static final Logger log = LoggerFactory.getLogger(NoteService.class);

    public static final int CONTENT_PREVIEW = 600;
    public static final int MAX_TITLE = 500;
    public static final String FROM_PROMPT = "from-prompt";

    private final NoteRepository repository;
    private final WorkspaceService workspaces;
    private final NotebookService notebooks;
    private final PromptService prompts;
    private final Tagging tagging;
    private final SaveRules rules;
    private final ApplicationEventPublisher events;

    NoteService(NoteRepository repository, WorkspaceService workspaces, NotebookService notebooks, PromptService prompts,
            Tagging tagging, ApplicationEventPublisher events, SaveRules rules) {
        this.rules = rules;
        this.repository = repository;
        this.workspaces = workspaces;
        this.notebooks = notebooks;
        this.prompts = prompts;
        this.tagging = tagging;
        this.events = events;
    }

    @Transactional
    public Note create(NoteInput in) {
        return create(in, PromptService.DEFAULT_SOURCE);
    }

    private NoteInput cleaned(NoteInput in) {
        return new NoteInput(in.workspace(), in.workspaceId(), in.notebook(), in.notebookId(),
                rules.clean(in.title()), rules.clean(in.content()), in.tags(), in.source(), in.model(),
                in.sourcePromptId(), rules.clean(in.sourcePrompt()));
    }

    @Transactional
    public Note create(NoteInput in, String defaultSource) {
        rules.requireRoom();
        in = cleaned(in);
        String content = requireContent(in.content());
        Text.requireNoNul(in.title(), "title");
        Text.requireNoNul(in.sourcePrompt(), "sourcePrompt");
        Notebook notebook = place(in.notebookId(), in.notebook(), in.workspaceId(), in.workspace());
        if (in.sourcePromptId() != null && !repository.promptExists(in.sourcePromptId())) {
            throw new NotFoundException("Prompt #" + in.sourcePromptId() + " doesn't exist; it may have been deleted");
        }
        String title = in.title() == null || in.title().isBlank()
                ? Text.deriveTitle(in.sourcePrompt(), content) : Text.truncate(in.title().strip(), MAX_TITLE);
        String source = Optional.ofNullable(Text.meta(in.source(), PromptService.MAX_SOURCE)).orElse(defaultSource);
        // the given tags plus tags worked out from the title and content (on this PC)
        long id = repository.insert(notebook.workspaceId(), notebook.id(), title, content,
                tagging.forNew(in.tags(), title, content), source, Text.meta(in.model(), PromptService.MAX_MODEL),
                in.sourcePromptId(), in.sourcePrompt());
        workspaces.bringBack(notebook.workspaceId()); // new work there: an archived workspace comes back to the list
        return get(id);
    }

    /**
     * Promotes a backed-up exchange: content = response, workspace = the prompt's, source "from-prompt", model and
     * source id from the prompt, prompt tags unless a non-empty replacement is given, source prompt unless excluded.
     */
    @Transactional
    public Note promote(long promptId, PromoteRequest request) {
        PromptEntry prompt = prompts.get(promptId);
        PromoteRequest req = request == null ? new PromoteRequest(null, null, null, null, null) : request;
        if (prompt.response() == null || prompt.response().isBlank()) {
            throw new BadRequestException("Prompt #" + promptId + " has no answer, so there is nothing to save as a note");
        }
        Notebook notebook;
        if (req.notebookId() != null) {
            notebook = notebooks.get(req.notebookId());
            if (notebook.workspaceId() != prompt.workspaceId()) {
                throw new BadRequestException("Notebook \"" + notebook.name() + "\" is in another workspace: choose a notebook "
                        + "in the prompt's workspace");
            }
        } else {
            notebook = notebooks.resolveInWorkspace(workspaces.get(prompt.workspaceId()), req.notebook());
        }
        boolean includePrompt = req.includePrompt() == null || req.includePrompt();
        // the prompt's tags (an edit form sends them back as they are) carry over as chosen only where someone chose
        // them; the note's own text gets its own automatic tags
        List<String> given = req.tags() == null ? List.of() : Text.normalizeTags(req.tags());
        List<String> tags = given.isEmpty() || given.equals(prompt.tags()) ? prompts.chosenTags(prompt.id()) : given;
        return create(new NoteInput(null, null, null, notebook.id(), req.title(), prompt.response(), tags, FROM_PROMPT,
                prompt.model(), prompt.id(), includePrompt ? prompt.prompt() : null), FROM_PROMPT);
    }

    public Note get(long id) {
        return repository.findById(id).orElseThrow(() -> notFound(id));
    }

    /** What a note that isn't there gets: also one an AI tool may not read (its workspace is hidden from them). */
    public static NotFoundException notFound(long id) {
        return new NotFoundException("Note #" + id + " doesn't exist; it may have been deleted");
    }

    /**
     * Partial update: null fields keep their value; title and content must not become blank. Moving: by
     * {@code notebookId}, or by {@code notebook} name (+ optional {@code workspaceId}, default the note's workspace),
     * auto-creating the named notebook.
     */
    @Transactional
    public Note update(long id, NoteInput in) {
        in = cleaned(in);
        Note current = get(id);
        String title = in.title() != null ? requireTitle(in.title()) : current.title();
        String content = in.content() != null ? requireContent(in.content()) : current.content();
        // changed tags are the caller's own from now on; otherwise redo the automatic part for the new text
        Tagging.Tags tags = tagging.forEdit(in.tags(), repository.tagState(id), title, content);
        Notebook target;
        if (in.notebookId() != null) {
            target = notebooks.get(in.notebookId());
        } else if (in.notebook() != null && !in.notebook().isBlank()) {
            Workspace ws = in.workspaceId() != null ? workspaces.get(in.workspaceId()) : workspaces.get(current.workspaceId());
            target = notebooks.resolveInWorkspace(ws, in.notebook());
        } else {
            target = notebooks.get(current.notebookId());
        }
        repository.update(id, target.workspaceId(), target.id(), title, content, tags);
        return get(id);
    }

    /**
     * Tags up to {@code limit} notes that the current tag extractor hasn't seen. Keeps their chosen tags; leaves
     * updated_at alone.
     *
     * @return how many notes were looked at
     */
    @Transactional
    public int tagUntagged(int limit) {
        List<NoteRepository.Untagged> rows = repository.untagged(Tagging.VERSION, limit);
        for (NoteRepository.Untagged row : rows) {
            Tagging.Tags tags;
            try {
                tags = tagging.redo(row.tags(), row.autoTags(), row.title(), row.content());
            } catch (RuntimeException | StackOverflowError e) {
                // one note the tagger can't read never stops the others: it keeps its tags and isn't tried again
                log.warn("Could not add automatic tags to note #{}; keeping its tags", row.id(), e);
                tags = new Tagging.Tags(row.tags(), row.autoTags());
            }
            repository.retag(row.id(), tags, Tagging.VERSION);
        }
        return rows.size();
    }

    /** What pinning a note for AI tools did: the note, and since when it is pinned (null: unpinned). */
    public record AiPinning(long id, Instant aiPinnedAt) {
    }

    /**
     * Pins this note for AI tools: the AI tools connected over MCP list it as a resource, to bring it into a new
     * session in one pick (a project brief, a style guide, how you like answers). Again keeps the first time. Not an
     * edit.
     */
    @Transactional
    public AiPinning pinForAi(long id) {
        if (repository.pinForAi(id, true) == 0) {
            throw notFound(id);
        }
        events.publishEvent(new AiPinsChanged());
        return new AiPinning(id, repository.aiPinnedAt(id).orElseThrow());
    }

    /** Unpins this note for AI tools; again is fine. */
    @Transactional
    public AiPinning unpinForAi(long id) {
        if (repository.pinForAi(id, false) == 0) {
            throw notFound(id);
        }
        events.publishEvent(new AiPinsChanged());
        return new AiPinning(id, null);
    }

    /** Whether this note is pinned for AI tools. */
    public boolean pinnedForAi(long id) {
        return repository.aiPinnedAt(id).isPresent();
    }

    /** A note pinned for AI tools as they list it: its name (its title, cut like a conversation's), where it is. */
    public record PinnedNote(long id, String name, String notebook, String workspace) {
    }

    /**
     * The notes pinned for AI tools that AI tools may read (not in a workspace hidden from them), in the order they
     * were pinned: at most {@value PromptService#PINNED_MOST}.
     */
    public List<PinnedNote> pinnedNotes() {
        return repository.pinnedForAi(PromptService.PINNED_MOST);
    }

    /** The name AI tools list a pinned note by: its title, cut to {@value PromptService#PINNED_NAME} characters. */
    public static String pinnedName(String title, long id) {
        String name = title == null ? "" : title.strip();
        if (name.isEmpty()) {
            return "Note " + id;
        }
        return name.length() <= PromptService.PINNED_NAME ? name
                : name.substring(0, PromptService.PINNED_NAME - 1).stripTrailing() + "…";
    }

    @Transactional
    public void delete(long id) {
        if (repository.delete(id) == 0) {
            throw new NotFoundException("Note #" + id + " doesn't exist; it may have been deleted");
        }
    }

    /** Ignores null, duplicate and unknown ids; returns how many notes were actually deleted. */
    @Transactional
    public int bulkDelete(List<Long> ids) {
        List<Long> clean = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        return clean.isEmpty() ? 0 : repository.deleteAll(clean);
    }

    /**
     * Newest-updated first without a query; with a query (full-text mode) full-text rank OR case-insensitive substring
     * over title/content/tags. Optional notebook filters by id or case-insensitive name.
     */
    @Transactional(readOnly = true)
    public PageResult<NoteSummary> search(SearchCriteria c, Long notebookId, String notebookName) {
        return search(c, notebookId, notebookName, NoteOrder.EDITED);
    }

    /** As above, in the given order: any but the usual one holds while searching for words too. */
    @Transactional(readOnly = true)
    public PageResult<NoteSummary> search(SearchCriteria c, Long notebookId, String notebookName, NoteOrder order) {
        long start = System.nanoTime();
        SearchCriteria notesOnly = new SearchCriteria(c.q(), c.mode(), SearchScope.ALL, c.sort(), c.workspaceId(), null,
                c.tags(), c.from(), c.to(), c.page(), c.size());
        SearchCriteria criteria = c.aiTools() ? notesOnly.forAiTools() : notesOnly; // an AI tool's search stays one
        TextSearchSql.Parts parts = TextSearchSql.build(SearchTarget.NOTES, criteria, repository::tsQueryIsEmpty);
        if (notebookId != null) {
            parts = parts.and("n.notebook_id = :notebookId", "notebookId", notebookId);
        }
        if (notebookName != null && !notebookName.isBlank()) {
            parts = parts.and("lower(nb.name) = lower(:notebookName)", "notebookName", notebookName.strip());
        }
        if (criteria.mode() == SearchMode.FUZZY) {
            repository.useFuzzyThreshold();
        }
        long total = repository.count(parts);
        List<NoteSummary> items = total == 0 || criteria.offset() >= total ? List.of()
                : repository.search(parts, criteria.sort(), order.sql(), criteria.size(), criteria.offset());
        return new PageResult<>(items, total, criteria.page(), criteria.size(), (System.nanoTime() - start) / 1_000_000);
    }

    /** Tag usage counts for the sidebar (notes have no model); count desc then tag, at most 100. */
    public Facets facets(Long workspaceId) {
        return new Facets(List.of(), repository.tagCounts(workspaceId), null, List.of());
    }

    private Notebook place(Long notebookId, String notebookName, Long workspaceId, String workspaceName) {
        if (notebookId != null) {
            return notebooks.get(notebookId);
        }
        Workspace ws = workspaces.resolve(workspaceId, workspaceName, null);
        return notebooks.resolveInWorkspace(ws, notebookName);
    }

    private static String requireContent(String content) {
        if (content == null || content.isBlank()) {
            throw new BadRequestException("The note is empty: write some content to save it (content is required)");
        }
        Text.requireNoNul(content, "content");
        return content;
    }

    private static String requireTitle(String title) {
        if (title.isBlank()) {
            throw new BadRequestException("The note title can't be blank");
        }
        Text.requireNoNul(title, "title");
        return Text.truncate(title.strip(), MAX_TITLE);
    }

    /** Body of {@code POST /api/prompts/{id}/promote}; every field is optional. */
    public record PromoteRequest(Long notebookId, String notebook, String title, List<String> tags,
            Boolean includePrompt) {
    }
}
