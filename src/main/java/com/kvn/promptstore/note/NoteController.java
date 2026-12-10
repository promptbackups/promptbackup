package com.kvn.promptstore.note;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import com.kvn.promptstore.notebook.NoteOrder;
import com.kvn.promptstore.prompt.Facets;
import com.kvn.promptstore.search.PageResult;
import com.kvn.promptstore.search.SearchCriteria;

@RestController
class NoteController {

    private final NoteService service;

    NoteController(NoteService service) {
        this.service = service;
    }

    @PostMapping("/api/notes")
    @ResponseStatus(HttpStatus.CREATED)
    Note create(@RequestBody NoteInput input) {
        return service.create(input);
    }

    /** Save a backed-up exchange as a note (response → content, prompt → source prompt). */
    @PostMapping("/api/prompts/{id}/promote")
    @ResponseStatus(HttpStatus.CREATED)
    Note promote(@PathVariable long id, @RequestBody(required = false) NoteService.PromoteRequest request) {
        return service.promote(id, request);
    }

    @GetMapping("/api/notes/{id}")
    Note get(@PathVariable long id) {
        return service.get(id);
    }

    @PutMapping("/api/notes/{id}")
    Note update(@PathVariable long id, @RequestBody NoteInput input) {
        return service.update(id, input);
    }

    @DeleteMapping("/api/notes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id) {
        service.delete(id);
    }

    /** Pin for AI tools: the AI tools connected over MCP list this note, to bring it into a new session in one pick. */
    @PutMapping("/api/notes/{id}/ai-pinned")
    NoteService.AiPinning pinForAi(@PathVariable long id) {
        return service.pinForAi(id);
    }

    @DeleteMapping("/api/notes/{id}/ai-pinned")
    NoteService.AiPinning unpinForAi(@PathVariable long id) {
        return service.unpinForAi(id);
    }

    @PostMapping("/api/notes/bulk-delete")
    Map<String, Integer> bulkDelete(@RequestBody BulkDeleteRequest request) {
        return Map.of("deleted", service.bulkDelete(request.ids()));
    }

    @GetMapping("/api/notes/facets")
    Facets facets(@RequestParam(required = false) Long workspaceId) {
        return service.facets(workspaceId);
    }

    /**
     * Same query parameters as prompt search plus {@code notebookId} / {@code notebook} (name) and {@code order}
     * (edited, the usual; newest, oldest or title hold while searching too and come before {@code sort}).
     */
    @GetMapping("/api/notes/search")
    PageResult<NoteSummary> search(@RequestParam(required = false) String q,
            @RequestParam(required = false) String mode, @RequestParam(required = false) String sort,
            @RequestParam(required = false) Long workspaceId, @RequestParam(required = false) Long notebookId,
            @RequestParam(required = false) String notebook, @RequestParam(required = false) List<String> tags,
            @RequestParam(required = false) List<String> tag, @RequestParam(required = false) String from,
            @RequestParam(required = false) String to, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, @RequestParam(required = false) String order) {
        NoteOrder noteOrder = NoteOrder.fromSearch(order);
        return service.search(SearchCriteria.fromRequest(q, mode, null, sort, workspaceId, null, merge(tags, tag), from,
                to, page, size, null), notebookId, notebook, noteOrder);
    }

    static List<String> merge(List<String> a, List<String> b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return java.util.stream.Stream.concat(a.stream(), b.stream()).toList();
    }

    record BulkDeleteRequest(List<Long> ids) {
    }
}
