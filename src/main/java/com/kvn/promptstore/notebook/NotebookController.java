package com.kvn.promptstore.notebook;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/notebooks")
class NotebookController {

    private final NotebookService service;

    NotebookController(NotebookService service) {
        this.service = service;
    }

    /** Notebooks (with note counts), optionally of one workspace. */
    @GetMapping
    List<Notebook> list(@RequestParam(required = false) Long workspaceId) {
        return service.list(workspaceId);
    }

    @GetMapping("/{id}")
    Notebook get(@PathVariable long id) {
        return service.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Notebook create(@RequestBody NotebookRequest request) {
        return service.create(request.workspaceId(), request.workspace(), request.name());
    }

    @PutMapping("/{id}")
    Notebook rename(@PathVariable long id, @RequestBody NotebookRequest request) {
        return service.rename(id, request.name());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id) {
        service.delete(id);
    }

    /** How it lists its notes: {"order": "edited" | "newest" | "oldest" | "title"}. */
    @PutMapping("/{id}/note-order")
    Notebook noteOrder(@PathVariable long id, @RequestBody NoteOrderRequest request) {
        return service.noteOrder(id, request.order());
    }

    record NotebookRequest(Long workspaceId, String workspace, String name) {
    }

    record NoteOrderRequest(String order) {
    }
}
