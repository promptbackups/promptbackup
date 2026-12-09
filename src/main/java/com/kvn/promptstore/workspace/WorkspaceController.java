package com.kvn.promptstore.workspace;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workspaces")
class WorkspaceController {

    private final WorkspaceService service;

    WorkspaceController(WorkspaceService service) {
        this.service = service;
    }

    /** Alphabetical, with prompt and note counts. */
    @GetMapping
    List<Workspace> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    Workspace get(@PathVariable long id) {
        return service.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Workspace create(@RequestBody WorkspaceRequest request) {
        return service.create(request.name(), request.description(), request.path());
    }

    @PutMapping("/{id}")
    Workspace update(@PathVariable long id, @RequestBody WorkspaceRequest request) {
        return service.update(id, request.name(), request.description(), request.path());
    }

    /** Out of the sidebar's list: nothing in it changes, its chats are still found. */
    @PutMapping("/{id}/archive")
    Workspace archive(@PathVariable long id) {
        return service.archive(id);
    }

    /** Back in the sidebar's list. */
    @DeleteMapping("/{id}/archive")
    Workspace restore(@PathVariable long id) {
        return service.restore(id);
    }

    /** Hidden from AI tools: nothing in it is found or read through MCP; the app shows it as before. */
    @PutMapping("/{id}/ai-hidden")
    Workspace hideFromAi(@PathVariable long id) {
        return service.hideFromAi(id);
    }

    /** AI tools find and read it again. */
    @DeleteMapping("/{id}/ai-hidden")
    Workspace showToAi(@PathVariable long id) {
        return service.showToAi(id);
    }

    /** Its colour: blue, yellow or red. */
    @PutMapping("/{id}/color")
    Workspace color(@PathVariable long id, @RequestBody ColorRequest request) {
        return service.color(id, request.color());
    }

    /** No colour any more. */
    @DeleteMapping("/{id}/color")
    Workspace noColor(@PathVariable long id) {
        return service.noColor(id);
    }

    record ColorRequest(String color) {
    }

    /** Cascades to the workspace's prompts, notebooks and notes. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id) {
        service.delete(id);
    }
}
