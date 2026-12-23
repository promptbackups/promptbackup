package com.kvn.promptstore.workspace;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.support.AdvisoryLocks;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Workspace names are trimmed, at most 255 characters (rejected, never truncated) and unique case-insensitively
 * ("Prompt-Store" == "prompt-store"). Unnamed backups land in the {@value #DEFAULT_NAME} workspace.
 */
@Service
public class WorkspaceService {

    public static final String DEFAULT_NAME = "default";
    public static final int MAX_NAME = 255;
    /**
     * The colours a workspace can have, as the page draws them: any two of them, and each next to the teal of a
     * workspace without one, stay easy to tell apart in both themes (more colours would start to look alike).
     */
    public static final List<String> COLORS = List.of("blue", "yellow", "red");

    private final WorkspaceRepository repository;
    private final AdvisoryLocks locks;

    WorkspaceService(WorkspaceRepository repository, AdvisoryLocks locks) {
        this.repository = repository;
        this.locks = locks;
    }

    public List<Workspace> list() {
        return repository.findAll();
    }

    public Workspace get(long id) {
        return repository.findById(id).orElseThrow(() -> notFound(id));
    }

    private static NotFoundException notFound(long id) {
        return new NotFoundException("Workspace #" + id + " doesn't exist; it may have been deleted");
    }

    public Optional<Workspace> findById(long id) {
        return repository.findById(id);
    }

    /**
     * The advisory-lock key {@link #resolve} takes for this id or name. Names are lowered by PostgreSQL, exactly like
     * the {@code lower(name)} unique index, so names the database treats as equal always share one lock.
     */
    public String lockKey(Long id, String name) {
        if (id != null) {
            return "workspace:id:" + id;
        }
        String clean = name == null || name.isBlank() ? DEFAULT_NAME : requireName(name);
        return locks.lowerKey("workspace:name:", clean);
    }

    public Optional<Workspace> findByName(String name) {
        return name == null || name.isBlank() ? Optional.empty() : repository.findByName(name.strip());
    }

    /** Returns the workspace with this name, creating it on first use (used by automatic backups). */
    @Transactional
    public Workspace findOrCreate(String name) {
        return resolve(null, name, null);
    }

    /**
     * Resolves by id when given, otherwise by trimmed case-insensitive name (default {@value #DEFAULT_NAME}),
     * auto-creating it under an advisory lock. A non-blank {@code path} fills a workspace that has none.
     */
    @Transactional
    public Workspace resolve(Long id, String name, String path) {
        String cleanPath = path == null || path.isBlank() ? null : path.strip();
        locks.lock(lockKey(id, name));
        if (id != null) {
            return fillPathClean(get(id), cleanPath);
        }
        String clean = name == null || name.isBlank() ? DEFAULT_NAME : requireName(name);
        Optional<Workspace> existing = repository.findByName(clean);
        if (existing.isPresent()) {
            return fillPathClean(existing.get(), cleanPath);
        }
        // A writer that skipped the advisory lock may create the same name concurrently: the insert then waits for
        // it and does nothing, and the re-read (a new statement) sees the committed row.
        return repository.insertIfAbsent(clean, cleanPath).map(this::get)
                .or(() -> repository.findByName(clean).map(ws -> fillPathClean(ws, cleanPath)))
                .orElseThrow(() -> new IllegalStateException("workspace '" + clean + "' vanished during creation"));
    }

    @Transactional
    public Workspace create(String name, String description, String path) {
        String clean = requireName(name);
        locks.lock(lockKey(null, clean));
        if (repository.findByName(clean).isPresent()) {
            throw alreadyExists(clean);
        }
        try {
            return get(repository.insert(clean, blankToNull(description), blankToNull(path)));
        } catch (DuplicateKeyException e) {
            throw alreadyExists(clean);
        }
    }

    /**
     * Takes it out of the sidebar's list: nothing in it changes and its chats are still found. Archiving again keeps
     * the first time.
     */
    @Transactional
    public Workspace archive(long id) {
        repository.archive(id);
        return get(id); // none with this id: 404
    }

    /** Puts it back in the sidebar's list. */
    @Transactional
    public Workspace restore(long id) {
        repository.restore(id);
        return get(id); // none with this id: 404
    }

    /**
     * Hides it from AI tools: nothing in it is found or read through MCP any more ({@link AiHidden}); the app shows it
     * as before and saving to it still works. Hiding again keeps the first time.
     */
    @Transactional
    public Workspace hideFromAi(long id) {
        repository.hideFromAi(id);
        return get(id); // none with this id: 404
    }

    /** AI tools find and read it again, like any other. */
    @Transactional
    public Workspace showToAi(long id) {
        repository.showToAi(id);
        return get(id); // none with this id: 404
    }

    /**
     * Gives it a colour, read in any case and with spaces around: one of {@link #COLORS}. The colour only changes how
     * it looks: nothing in it changes.
     */
    @Transactional
    public Workspace color(long id, String color) {
        if (color == null || color.isBlank()) {
            throw new BadRequestException("Pick a colour: blue, yellow or red (or remove the colour)");
        }
        String clean = color.strip().toLowerCase(java.util.Locale.ROOT);
        if (!COLORS.contains(clean)) {
            throw new BadRequestException("The colour must be blue, yellow or red");
        }
        get(id); // none with this id: 404
        repository.color(id, clean);
        return get(id);
    }

    /** Takes its colour away: it looks like any other again. */
    @Transactional
    public Workspace noColor(long id) {
        get(id); // none with this id: 404
        repository.color(id, null);
        return get(id);
    }

    /** The most workspaces one order may name. */
    public static final int MOST_IN_ORDER = 10_000;

    /**
     * Puts the workspaces in an order of the user's own: those named take places 1, 2, 3 ..., and the rest follow as
     * they were listed (archived ones too: they keep a place for when they come back). Every menu that picks a
     * workspace lists them in this order; a new workspace goes after the last one. Returns how many there are.
     */
    @Transactional
    public long order(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new BadRequestException("Name the workspaces in the order you want them, the first one first");
        }
        if (ids.size() > MOST_IN_ORDER) {
            throw new BadRequestException("Name at most " + MOST_IN_ORDER + " workspaces in one order (there were "
                    + ids.size() + ")");
        }
        if (ids.contains(null) || new HashSet<>(ids).size() != ids.size()) {
            throw new BadRequestException("Name each workspace once, by its id");
        }
        List<Long> listed = repository.lockIdsInOrder();
        Set<Long> here = new HashSet<>(listed);
        ids.stream().filter(id -> !here.contains(id)).findFirst().ifPresent(id -> {
            throw notFound(id);
        });
        Set<Long> named = new HashSet<>(ids);
        List<Long> order = new ArrayList<>(ids);
        listed.stream().filter(id -> !named.contains(id)).forEach(order::add);
        repository.place(order);
        return order.size();
    }

    /** "Back to A-Z": no order of the user's own any more, the workspaces are listed by name. */
    @Transactional
    public long byName() {
        repository.clearPlaces();
        return repository.count();
    }

    /** Whether the workspaces are in an order of the user's own (a restore never changes it). */
    public boolean inOwnOrder() {
        return repository.inOwnOrder();
    }

    /** A restore into workspaces listed by name: this one takes its place from the file (null: none). */
    @Transactional
    public void placeAsInBackup(long id, Long place) {
        repository.place(id, place);
    }

    /** A restore onto workspaces in an order of the user's own: the ones it made go after the others, in this order. */
    @Transactional
    public void placeAtTheEnd(List<Long> ids) {
        if (!ids.isEmpty()) {
            repository.placeAtTheEnd(ids);
        }
    }

    /** New work saved to it (a new chat or note): an archived workspace comes back to the list by itself. */
    public void bringBack(long id) {
        repository.bringBack(id);
    }

    @Transactional
    public Workspace update(long id, String name, String description, String path) {
        String clean = requireName(name);
        locks.lock(lockKey(id, null));
        locks.lock(lockKey(null, clean));
        get(id);
        if (repository.findByName(clean).filter(other -> other.id() != id).isPresent()) {
            throw alreadyExists(clean);
        }
        try {
            // path: null keeps the current one, blank clears it
            repository.update(id, clean, blankToNull(description), path == null ? null : path.strip());
        } catch (DuplicateKeyException e) {
            throw alreadyExists(clean);
        }
        return get(id);
    }

    @Transactional
    public void delete(long id) {
        if (repository.delete(id) == 0) {
            throw new NotFoundException("Workspace #" + id + " doesn't exist; it may have been deleted");
        }
    }

    /**
     * The workspace with this folder, when it has none ({@code path} blank: as it is). Without the workspace's lock:
     * a save takes it after its chats' locks ({@link com.kvn.promptstore.support.AdvisoryLocks}), and the statement
     * fills only a workspace that still has no folder.
     */
    @Transactional
    public Workspace fillPath(Workspace ws, String path) {
        return fillPathClean(ws, path == null || path.isBlank() ? null : path.strip());
    }

    private Workspace fillPathClean(Workspace ws, String path) {
        if (path != null && (ws.path() == null || ws.path().isBlank())) {
            repository.fillPathIfMissing(ws.id(), path);
            return get(ws.id());
        }
        return ws;
    }

    private static ConflictException alreadyExists(String name) {
        return new ConflictException("Workspace \"" + name + "\" already exists");
    }

    /** Trimmed, non-blank, at most 255 characters — rejected (never truncated) otherwise. */
    public static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new BadRequestException("The workspace needs a name");
        }
        String clean = name.strip();
        if (clean.length() > MAX_NAME) {
            throw new BadRequestException("The workspace name is too long: use at most " + MAX_NAME + " characters");
        }
        return clean;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
