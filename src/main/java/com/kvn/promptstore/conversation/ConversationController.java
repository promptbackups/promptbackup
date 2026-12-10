package com.kvn.promptstore.conversation;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The conversations list: every conversation and session once, found by its name or its first question. */
@RestController
class ConversationController {

    private final ConversationService service;

    ConversationController(ConversationService service) {
        this.service = service;
    }

    @GetMapping("/api/conversations")
    ConversationPage list(@RequestParam(required = false) String q, @RequestParam(required = false) Long workspaceId,
            @RequestParam(required = false) String sort, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return service.list(q, workspaceId, sort, page, size);
    }

    /** The conversations pinned to the top, for the sidebar's Pinned list: the newest pin first. */
    @GetMapping("/api/conversations/pinned")
    ConversationPage.Pinned pinned() {
        return service.pinned();
    }
}
