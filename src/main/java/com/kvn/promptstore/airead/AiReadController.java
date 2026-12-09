package com.kvn.promptstore.airead;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** What AI tools read: listed (newest first, a page at a time, found by words), counted and cleared. */
@RestController
@RequestMapping("/api/ai-reads")
class AiReadController {

    private final AiReadService service;

    AiReadController(AiReadService service) {
        this.service = service;
    }

    @GetMapping
    AiReadService.Page list(@RequestParam(required = false) String q, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return service.list(q, page, size);
    }

    @GetMapping("/summary")
    AiReadService.Summary summary() {
        return service.summary();
    }

    @DeleteMapping
    AiReadService.Cleared clear() {
        return service.clear();
    }
}
