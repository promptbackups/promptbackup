package com.kvn.promptstore.savedsearch;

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

/** Saved searches: listed by name, saved, renamed and deleted. Running one is an ordinary search. */
@RestController
@RequestMapping("/api/saved-searches")
class SavedSearchController {

    private final SavedSearchService service;

    SavedSearchController(SavedSearchService service) {
        this.service = service;
    }

    @GetMapping
    List<SavedSearch> list() {
        return service.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    SavedSearch create(@RequestBody SavedSearchRequest request) {
        return service.create(request);
    }

    /** Renames; the search itself stays as it was saved. */
    @PutMapping("/{id}")
    SavedSearch rename(@PathVariable long id, @RequestBody RenameRequest request) {
        return service.rename(id, request.name());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id) {
        service.delete(id);
    }

    record RenameRequest(String name) {
    }
}
