package com.kvn.promptstore.template;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import com.kvn.promptstore.secret.Secrets;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.OwnPage;
import tools.jackson.databind.json.JsonMapper;

/**
 * Prompt templates, the prompts of the prompt library: listed by name, saved, edited, starred and deleted, and their
 * uses counted on this PC; imported from and exported to CSV or JSON files. Filling one in, searching and sorting happen
 * in the page.
 */
@RestController
@RequestMapping("/api/templates")
class TemplateController {

    private final TemplateService service;
    private final JsonMapper json;

    TemplateController(TemplateService service, JsonMapper json) {
        this.service = service;
        this.json = json;
    }

    /** What the CSV or JSON file in the body would add; nothing changes. */
    @PostMapping("/import/preview")
    TemplateImport previewImport(HttpServletRequest request) throws IOException {
        return service.previewImport(file(request));
    }

    /** Adds the file's new prompts. */
    @PostMapping("/import")
    TemplateImport importFile(HttpServletRequest request) throws IOException {
        return service.importPrompts(file(request));
    }

    private List<TemplateFiles.Row> file(HttpServletRequest request) throws IOException {
        // one byte more than allowed tells a file too large, without reading all of it
        return TemplateFiles.read(request.getInputStream().readNBytes(TemplateFiles.MAX_BYTES + 1), json);
    }

    /** The prompts ({@code ids}, else all) as a file to keep or share. */
    @GetMapping("/export")
    ResponseEntity<byte[]> export(@RequestHeader(name = "Sec-Fetch-Site", required = false) String site,
            @RequestParam(defaultValue = "json") String format, @RequestParam(required = false) Set<Long> ids) {
        OwnPage.only(site, "Prompts are exported only from PromptBackup's own page: open PromptBackup on this computer "
                + "and choose Export\u2026 in the Prompt library.");
        boolean csv = format.equals("csv");
        if (!csv && !format.equals("json")) {
            throw new BadRequestException("Export as csv or json");
        }
        List<PromptTemplate> prompts = chosen(ids);
        String file = csv ? TemplateFiles.csv(prompts) : TemplateFiles.json(prompts, json);
        String name = "promptbackup-prompts-" + LocalDate.now() + "." + format;
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build()
                        .toString())
                .contentType(MediaType.parseMediaType(csv ? "text/csv;charset=UTF-8" : "application/json"))
                .body(file.getBytes(StandardCharsets.UTF_8));
    }

    /** What to warn of before exporting these. */
    @GetMapping("/export/check")
    TemplateExportCheck exportCheck(@RequestParam(required = false) Set<Long> ids) {
        List<PromptTemplate> prompts = chosen(ids);
        List<TemplateExportCheck.Secret> secrets = new ArrayList<>();
        for (PromptTemplate t : prompts) {
            List<String> kinds = Stream.of(t.name(), t.body(), t.description(), String.join("\n", t.tags()))
                    .flatMap(text -> Secrets.find(text).stream()).map(f -> Secrets.label(f.kind())).distinct()
                    .toList();
            if (!kinds.isEmpty()) {
                secrets.add(new TemplateExportCheck.Secret(t.name(), kinds));
            }
        }
        return new TemplateExportCheck(secrets,
                prompts.stream().filter(TemplateFiles::looksLikeFormula).map(PromptTemplate::name).toList());
    }

    private List<PromptTemplate> chosen(Set<Long> ids) {
        return service.list().stream().filter(t -> ids == null || ids.contains(t.id())).toList();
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
