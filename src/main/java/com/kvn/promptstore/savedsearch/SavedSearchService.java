package com.kvn.promptstore.savedsearch;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.notebook.Notebook;
import com.kvn.promptstore.notebook.NotebookService;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.search.ContentKind;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.search.SearchMode;
import com.kvn.promptstore.search.SearchScope;
import com.kvn.promptstore.search.SortOrder;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;

/**
 * Saved searches keep the search box's values as they were, checked the way a search checks them, so a saved search
 * always runs. Names are trimmed, at most 255 characters and unique ignoring case. A notes search keeps its notebook
 * and leaves out what only answers have (the field searched, the model, stars).
 */
@Service
public class SavedSearchService {

    /** More than anyone clicks through; keeps the sidebar list short. */
    public static final int MAX_SAVED = 200;
    public static final int MAX_NAME = 255;

    static final String PROMPTS = "prompts";
    static final String NOTES = "notes";

    private final SavedSearchRepository repository;
    private final WorkspaceService workspaces;
    private final NotebookService notebooks;

    SavedSearchService(SavedSearchRepository repository, WorkspaceService workspaces, NotebookService notebooks) {
        this.repository = repository;
        this.workspaces = workspaces;
        this.notebooks = notebooks;
    }

    public List<SavedSearch> list() {
        return repository.findAll();
    }

    public SavedSearch get(long id) {
        return repository.findById(id).orElseThrow(() -> notFound(id));
    }

    @Transactional
    public SavedSearch create(SavedSearchRequest request) {
        SavedSearchValues values = check(request);
        if (repository.count() >= MAX_SAVED) {
            throw new BadRequestException("You already have " + MAX_SAVED + " saved searches, the most PromptBackup "
                    + "keeps. Delete one you no longer use, then save this one.");
        }
        long id = repository.insert(values, null).orElseThrow(() -> alreadyExists(
                repository.findByName(values.name()).map(SavedSearch::name).orElse(values.name())));
        return get(id);
    }

    /**
     * Restoring a backup: adds the saved search unless one with its name exists (or the list is full). Workspace and
     * notebook ids are this database's. Returns whether it was added.
     */
    @Transactional
    public boolean restore(SavedSearchRequest request, Instant createdAt) {
        SavedSearchValues values = check(request);
        return repository.count() < MAX_SAVED && repository.insert(values, createdAt).isPresent();
    }

    @Transactional
    public SavedSearch rename(long id, String name) {
        get(id);
        String clean = requireName(name);
        repository.findByName(clean).filter(other -> other.id() != id).ifPresent(other -> {
            throw alreadyExists(other.name());
        });
        try {
            repository.rename(id, clean);
        } catch (DuplicateKeyException e) {
            throw alreadyExists(clean);
        }
        return get(id);
    }

    @Transactional
    public void delete(long id) {
        if (repository.delete(id) == 0) {
            throw notFound(id);
        }
    }

    private SavedSearchValues check(SavedSearchRequest r) {
        String name = requireName(r.name());
        String view = view(r.view());
        boolean notes = NOTES.equals(view);
        String q = r.q() == null ? "" : r.q();
        if (q.length() > SearchCriteria.MAX_QUERY) {
            throw new BadRequestException("The search text is too long (" + q.length() + " characters): use at most "
                    + SearchCriteria.MAX_QUERY + ". A distinctive phrase is enough to find an item.");
        }
        String mode = SearchMode.from(r.mode()).name().toLowerCase(Locale.ROOT);
        String scope = notes ? "all" : SearchScope.from(r.scope()).name().toLowerCase(Locale.ROOT);
        String sort = SortOrder.from(r.sort()).name().toLowerCase(Locale.ROOT);
        String model = notes || r.model() == null || r.model().isBlank() ? null : r.model().strip();
        if (model != null && model.length() > PromptService.MAX_MODEL) {
            throw new BadRequestException("The model is too long: use at most " + PromptService.MAX_MODEL + " characters");
        }
        // the AI tool, as the chats' source: no chat is saved with a longer one
        String source = notes || r.source() == null || r.source().isBlank() ? null : r.source().strip();
        if (source != null && source.length() > PromptService.MAX_SOURCE) {
            throw new BadRequestException("The AI tool is too long: use at most " + PromptService.MAX_SOURCE
                    + " characters");
        }
        LocalDate from = day(r.from());
        LocalDate to = day(r.to());
        if (from != null && to != null && from.isAfter(to)) {
            throw new BadRequestException(
                    "The start date (from) is after the end date (to): swap them to search that period");
        }
        Long workspaceId = null;
        Workspace ws = null;
        if (r.workspaceId() != null) {
            ws = workspaces.get(r.workspaceId());
            workspaceId = ws.id();
        }
        Long notebookId = null;
        if (notes && r.notebookId() != null) {
            Notebook nb = notebooks.get(r.notebookId());
            if (ws != null && nb.workspaceId() != ws.id()) {
                throw new BadRequestException("Notebook \"" + nb.name() + "\" is in workspace \"" + nb.workspace()
                        + "\", not in \"" + ws.name() + "\"");
            }
            workspaceId = nb.workspaceId();
            notebookId = nb.id();
        }
        // notes hold no code library, stored media or highlights of their own to look for
        List<String> contains = notes ? List.of() : ContentKind.ids(ContentKind.parse(r.contains()));
        return new SavedSearchValues(name, view, workspaceId, notebookId, q, mode, scope, sort, model,
                Text.normalizeTags(r.tags()), from, to, !notes && Boolean.TRUE.equals(r.starred()), contains, source);
    }

    private static String view(String value) {
        if (value == null || value.isBlank()) {
            return PROMPTS;
        }
        String clean = value.strip().toLowerCase(Locale.ROOT);
        if (!clean.equals(PROMPTS) && !clean.equals(NOTES)) {
            throw new BadRequestException("Unknown view \"" + value + "\" (use prompts or notes)");
        }
        return clean;
    }

    private static LocalDate day(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw new BadRequestException("Invalid date \"" + value + "\" (use yyyy-MM-dd)");
        }
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new BadRequestException("The saved search needs a name");
        }
        String clean = name.strip();
        if (clean.length() > MAX_NAME) {
            throw new BadRequestException("The name is too long: use at most " + MAX_NAME + " characters");
        }
        return clean;
    }

    private static ConflictException alreadyExists(String taken) {
        return new ConflictException("A saved search named \"" + taken + "\" already exists: choose another name");
    }

    private static NotFoundException notFound(long id) {
        return new NotFoundException("Saved search #" + id + " doesn't exist; it may have been deleted");
    }
}
