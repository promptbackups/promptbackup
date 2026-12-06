package com.kvn.promptstore.trash;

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

/** Recently deleted: deleted chats, kept for 30 days to bring back. */
@RestController
@RequestMapping("/api/trash")
class TrashController {

    private final TrashService service;

    TrashController(TrashService service) {
        this.service = service;
    }

    @GetMapping
    TrashPage page(@RequestParam(required = false) String q, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return service.page(q, page, size);
    }

    @GetMapping("/summary")
    TrashService.Summary summary() {
        return service.summary();
    }

    /**
     * Every deleted chat the bin's search ({@code q}) finds, not only one page: how many, and the ids of the first
     * {@code limit} (at most and by default 10,000), last deleted first, to restore them all at once.
     */
    @GetMapping("/ids")
    TrashService.Ids ids(@RequestParam(required = false) String q, @RequestParam(required = false) Integer limit) {
        return service.ids(q, limit);
    }

    @PostMapping("/restore")
    RestoreResult restore(@RequestBody IdsRequest request) {
        return service.restore(request.ids());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteForever(@PathVariable long id) {
        service.deleteForever(id);
    }

    @DeleteMapping
    Map<String, Integer> empty() {
        return Map.of("deleted", service.empty());
    }

    record IdsRequest(List<Long> ids) {
    }
}
