package com.kvn.promptstore.highlight;

import java.util.List;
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

/** Highlights: a chat's highlights, added and listed with it; every highlight, newest first; notes changed; removed. */
@RestController
class HighlightController {

    private final HighlightService service;

    HighlightController(HighlightService service) {
        this.service = service;
    }

    @GetMapping("/api/prompts/{id}/highlights")
    List<Highlight> ofChat(@PathVariable long id) {
        return service.ofChat(id);
    }

    @PostMapping("/api/prompts/{id}/highlights")
    @ResponseStatus(HttpStatus.CREATED)
    Highlight add(@PathVariable long id, @RequestBody HighlightRequest request) {
        return service.add(id, request);
    }

    @GetMapping("/api/highlights")
    HighlightPage search(@RequestParam(required = false) String q, @RequestParam(required = false) Long workspaceId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return service.search(q, workspaceId, page, size);
    }

    /** Every highlight the list finds, in the order of their chats and their text, for one note of them. */
    @GetMapping("/api/highlights/gather")
    HighlightGather gather(@RequestParam(required = false) String q, @RequestParam(required = false) Long workspaceId) {
        return service.gather(q, workspaceId);
    }

    /** Changes the note; the passage stays as it was marked. */
    @PutMapping("/api/highlights/{id}")
    Highlight changeNote(@PathVariable long id, @RequestBody NoteRequest request) {
        return service.changeNote(id, request.note());
    }

    @DeleteMapping("/api/highlights/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable long id) {
        service.remove(id);
    }

    record NoteRequest(String note) {
    }
}
