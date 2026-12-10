package com.kvn.promptstore.checklist;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Checklists: the to-do lists of the answers, ticked off here; the answers themselves are never changed. */
@RestController
@RequestMapping("/api")
class ChecklistController {

    private final ChecklistService service;

    ChecklistController(ChecklistService service) {
        this.service = service;
    }

    /** The answer's checklist: its items in order, each done or not, and how many are left. */
    @GetMapping("/prompts/{id}/checklist")
    ChecklistView.Answer checklist(@PathVariable long id) {
        return service.checklist(id);
    }

    /** Ticks an item off ({"key", "done": true}) or unticks it ("done": false). Not an edit of the chat. */
    @PutMapping("/prompts/{id}/checklist/{position}")
    ChecklistView.Ticked tick(@PathVariable long id, @PathVariable int position,
            @RequestBody ChecklistView.TickRequest request) {
        return service.tick(id, position, request.key(), request.done());
    }

    /** The answers with items left to do (state=all: every answer with a checklist), the newest first. */
    @GetMapping("/checklists")
    ChecklistView.Page list(@RequestParam(required = false) String q, @RequestParam(required = false) Long workspaceId,
            @RequestParam(required = false) String state, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(q, workspaceId, state, page, size);
    }

    /** How many items are left, in how many answers, and how many answers have a checklist: the sidebar's. */
    @GetMapping("/checklists/summary")
    ChecklistView.Summary summary() {
        return service.summary();
    }
}
