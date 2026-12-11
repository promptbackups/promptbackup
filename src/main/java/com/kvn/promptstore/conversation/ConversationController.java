package com.kvn.promptstore.conversation;

import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
            @RequestParam(required = false) Integer size, @RequestParam(required = false) Integer atMost,
            @RequestParam(required = false) Integer quietMonths) {
        return service.list(q, workspaceId, sort, page, size, ConversationService.Tidy.of(atMost, quietMonths), false);
    }

    /**
     * Tidy up's "Select all": every chat of the conversations it finds (at most 10,000, whole conversations), to
     * delete or move them through the usual bulk actions. Only for a tidy-up (atMost or quietMonths given).
     */
    @GetMapping("/api/conversations/chat-ids")
    ConversationPage.ChatIds tidyChatIds(@RequestParam(required = false) String q,
            @RequestParam(required = false) Long workspaceId, @RequestParam(required = false) Integer atMost,
            @RequestParam(required = false) Integer quietMonths) {
        return service.tidyChatIds(q, workspaceId, ConversationService.Tidy.of(atMost, quietMonths));
    }

    /** The conversations pinned to the top, for the sidebar's Pinned list, in their order. */
    @GetMapping("/api/conversations/pinned")
    ConversationPage.Pinned pinned() {
        return service.pinned();
    }

    /** The body of an order of the Pinned list: a chat of each pinned conversation, the top one first. */
    record OrderRequest(List<Long> order) {
    }

    /** Puts the pinned conversations in this order; those not named follow. */
    @PutMapping("/api/conversations/pinned/order")
    ConversationService.PinnedOrder orderPinned(@RequestBody(required = false) OrderRequest request) {
        return service.orderPinned(request == null ? null : request.order());
    }

    /** The Pinned list back in the order of the pins, the newest first. */
    @DeleteMapping("/api/conversations/pinned/order")
    ConversationService.PinnedOrder newestPinFirst() {
        return service.newestPinFirst();
    }
}
