package com.kvn.promptstore.suggestion;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Suggestions from AI tools: made (here or with the MCP tool suggest_change), listed, applied and dismissed. */
@RestController
@RequestMapping("/api/suggestions")
class SuggestionController {

    private final SuggestionService service;

    SuggestionController(SuggestionService service) {
        this.service = service;
    }

    @GetMapping
    SuggestionService.Page list(@RequestParam(required = false) String q) {
        return service.list(q);
    }

    @GetMapping("/summary")
    SuggestionService.Summary summary() {
        return service.summary();
    }

    @PostMapping
    SuggestionService.Created suggest(@RequestBody SuggestionRequest request) {
        return service.suggest(request);
    }

    /**
     * {@code except}: the chats (or the marks, of an outdated one) its user unticked, which stay as they are;
     * {@code anchor}: for a mark, where its words are as the chat shows them, found by the page.
     */
    @PostMapping("/{id}/apply")
    SuggestionService.Applied apply(@PathVariable long id, @RequestBody(required = false) ApplyRequest request) {
        return service.apply(id, request == null ? null : request.except(), request == null ? null : request.anchor());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void dismiss(@PathVariable long id) {
        service.dismiss(id);
    }

    @PostMapping("/dismiss")
    Map<String, Integer> dismiss(@RequestBody DismissRequest request) {
        return Map.of("dismissed", service.dismiss(request == null ? null : request.ids()));
    }

    record ApplyRequest(List<Long> except, SuggestionService.Anchor anchor) {
    }

    record DismissRequest(List<Long> ids) {
    }
}
