package com.kvn.promptstore.notebook;

import java.util.List;
import java.util.Locale;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.support.AdvisoryLocks;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;

/** Notebook names are trimmed, ≤255 characters and unique case-insensitively inside their workspace. */
@Service
public class NotebookService {

    public static final String DEFAULT_NAME = "General";

    private final NotebookRepository repository;
    private final WorkspaceService workspaces;
    private final AdvisoryLocks locks;

    NotebookService(NotebookRepository repository, WorkspaceService workspaces, AdvisoryLocks locks) {
        this.repository = repository;
        this.workspaces = workspaces;
        this.locks = locks;
    }

    public List<Notebook> list(Long workspaceId) {
        return repository.findAll(workspaceId);
    }

    public Notebook get(long id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Notebook #" + id + " doesn't exist; it may have been deleted"));
    }

    /** Creating a notebook needs an explicit workspace (id or name, auto-created). */
    @Transactional
    public Notebook create(Long workspaceId, String workspaceName, String name) {
        if (workspaceId == null && (workspaceName == null || workspaceName.isBlank())) {
            throw new BadRequestException("Say which workspace the notebook belongs to (workspaceId or workspace)");
        }
        String clean = requireName(name);
        Workspace ws = workspaces.resolve(workspaceId, workspaceName, null);
        lock(ws.id(), clean);
        if (repository.findByName(ws.id(), clean).isPresent()) {
            throw alreadyExists(clean, ws.name());
        }
        try {
            return get(repository.insert(ws.id(), clean));
        } catch (DuplicateKeyException e) {
            throw alreadyExists(clean, ws.name());
        }
    }

    /** The named notebook (default "General") of the workspace, if it exists (case-insensitive). */
    public java.util.Optional<Notebook> findInWorkspace(long workspaceId, String name) {
        String clean = name == null || name.isBlank() ? DEFAULT_NAME : name.strip();
        return repository.findByName(workspaceId, clean);
    }

    /** Finds the named notebook (default "General") in the workspace, creating it when missing. */
    @Transactional
    public Notebook resolveInWorkspace(Workspace ws, String name) {
        String clean = name == null || name.isBlank() ? DEFAULT_NAME : requireName(name);
        lock(ws.id(), clean);
        return repository.findByName(ws.id(), clean).orElseGet(() -> get(repository.insert(ws.id(), clean)));
    }

    /** Rename keeps the workspace. */
    @Transactional
    public Notebook rename(long id, String name) {
        Notebook current = get(id);
        String clean = requireName(name);
        lock(current.workspaceId(), clean);
        if (repository.findByName(current.workspaceId(), clean).filter(other -> other.id() != id).isPresent()) {
            throw alreadyExists(clean, current.workspace());
        }
        try {
            repository.rename(id, clean);
        } catch (DuplicateKeyException e) {
            throw alreadyExists(clean, current.workspace());
        }
        return get(id);
    }

    /** How the notebook lists its notes; the usual order (the last edited first) is kept as none. */
    @Transactional
    public Notebook noteOrder(long id, String order) {
        get(id); // a notebook that isn't there is a 404, whatever the order
        NoteOrder chosen = NoteOrder.fromChoice(order);
        repository.noteOrder(id, chosen == NoteOrder.EDITED ? null : chosen.value());
        return get(id);
    }

    /** Cascades to the notebook's notes. */
    @Transactional
    public void delete(long id) {
        if (repository.delete(id) == 0) {
            throw new NotFoundException("Notebook #" + id + " doesn't exist; it may have been deleted");
        }
    }

    private void lock(long workspaceId, String name) {
        locks.lock("notebook:" + workspaceId + ":" + name.toLowerCase(Locale.ROOT));
    }

    private static ConflictException alreadyExists(String name, String workspace) {
        return new ConflictException("Notebook \"" + name + "\" already exists in workspace \"" + workspace + "\"");
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new BadRequestException("The notebook needs a name");
        }
        String clean = name.strip();
        if (clean.length() > WorkspaceService.MAX_NAME) {
            throw new BadRequestException("The notebook name is too long: use at most " + WorkspaceService.MAX_NAME + " characters");
        }
        return clean;
    }
}
