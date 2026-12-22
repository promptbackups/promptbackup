package com.kvn.promptstore.template;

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

/**
 * Prompt templates, the prompts of the prompt library: listed by name, saved, edited, starred and deleted, and their
 * uses counted on this PC. Filling one in, searching and sorting happen in the page.
 */
@RestController
@RequestMapping("/api/templates")
class TemplateController {

    private final TemplateService service;

    TemplateController(TemplateService service) {
        this.service = service;
    }

    @GetMapping
    List<PromptTemplate> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    PromptTemplate get(@PathVariable long id) {
        return service.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    PromptTemplate create(@RequestBody TemplateRequest request) {
        return service.create(request);
    }

    @PutMapping("/{id}")
    PromptTemplate update(@PathVariable long id, @RequestBody TemplateRequest request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id) {
        service.delete(id);
    }

    /** Stars it in the library; starring again keeps the first time. */
    @PutMapping("/{id}/star")
    PromptTemplate star(@PathVariable long id) {
        return service.star(id);
    }

    @DeleteMapping("/{id}/star")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unstar(@PathVariable long id) {
        service.unstar(id);
    }

    /**
     * It was used (copied, or filled in and copied) in the page: one more use, counted on this PC only. Answers with
     * the new count and time, not the whole prompt.
     */
    @PostMapping("/{id}/used")
    TemplateUses used(@PathVariable long id) {
        return service.used(id);
    }
}
