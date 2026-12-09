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

/**
 * Highlights: a chat's highlights, added and listed with it; every highlight, what still holds first, newest first;
 * notes and kinds changed; a mark that no longer holds; removed.
 */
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

    /**
     * The highlights of this chat's whole conversation (or session), in its order, for "Continue in a new chat";
     * {@code kind} as the list's ("decision,question,dead_end": its decisions, open questions and dead ends).
     */
    @GetMapping("/api/prompts/{id}/thread/highlights")
    HighlightGather ofConversation(@PathVariable long id, @RequestParam(required = false) List<String> kind) {
        return service.ofConversation(id, kind);
    }

    /**
     * {@code kind}: only decisions, only open questions, only dead ends, or several ("decision,question,dead_end": the
     * project's record); none: every highlight. What still holds comes first; {@code outdated=false}: only that.
     */
    @GetMapping("/api/highlights")
    HighlightPage search(@RequestParam(required = false) String q, @RequestParam(required = false) Long workspaceId,
            @RequestParam(required = false) List<String> kind, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, @RequestParam(defaultValue = "true") boolean outdated) {
        return service.search(q, workspaceId, kind, page, size, false, outdated);
    }

    /** Every highlight the list finds, in the order of their chats and their text, for one note of them. */
    @GetMapping("/api/highlights/gather")
    HighlightGather gather(@RequestParam(required = false) String q, @RequestParam(required = false) Long workspaceId,
            @RequestParam(required = false) List<String> kind, @RequestParam(defaultValue = "true") boolean outdated) {
        return service.gather(q, workspaceId, kind, outdated);
    }

    /** Changes the note; the passage stays as it was marked. */
    @PutMapping("/api/highlights/{id}")
    Highlight changeNote(@PathVariable long id, @RequestBody NoteRequest request) {
        return service.changeNote(id, request.note());
    }

    /** Makes it a decision, an open question or a dead end, or a plain highlight again (none); its note stays. */
    @PutMapping("/api/highlights/{id}/kind")
    Highlight changeKind(@PathVariable long id, @RequestBody KindRequest request) {
        return service.changeKind(id, request.kind());
    }

    /**
     * A decision, open question or dead end that no longer holds ({@code outdated} true: replaced or reversed,
     * answered, worth trying again), or holds again (false); the mark stays, as history.
     */
    @PutMapping("/api/highlights/{id}/outdated")
    Highlight markOutdated(@PathVariable long id, @RequestBody OutdatedRequest request) {
        return service.markOutdated(id, request.outdated());
    }

    @DeleteMapping("/api/highlights/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable long id) {
        service.remove(id);
    }

    record NoteRequest(String note) {
    }

    record KindRequest(String kind) {
    }

    record OutdatedRequest(Boolean outdated) {
    }
}
