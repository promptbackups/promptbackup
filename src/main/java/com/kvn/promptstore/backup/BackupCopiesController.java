package com.kvn.promptstore.backup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
import com.kvn.promptstore.backup.BackupDocument.ImportResult;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Backup & restore › Also keep a copy in…: the folder ({@code PUT} chooses it, {@code DELETE} stops the copies and
 * leaves the ones there), {@code POST /sync} tries again now (the page's Try again now, and the Start-menu step once
 * the folder is allowed), and the backups in that folder to restore from.
 */
@RestController
@RequestMapping("/api/backup/copies")
class BackupCopiesController {

    private final BackupCopies copies;
    private final BackupService service;

    BackupCopiesController(BackupCopies copies, BackupService service) {
        this.copies = copies;
        this.service = service;
    }

    /** {@code keepNewest}: "Keep only the newest N copies", null to keep them all. */
    record Choice(String folder, Integer keepNewest) {
    }

    @GetMapping
    BackupCopies.Status status() throws IOException {
        return copies.status();
    }

    @PutMapping
    BackupCopies.Status choose(@RequestBody(required = false) Choice choice) throws IOException {
        return choice == null ? copies.choose(null, null) : copies.choose(choice.folder(), choice.keepNewest());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void stop() {
        copies.stop();
    }

    @PostMapping("/sync")
    BackupCopies.Status sync() throws IOException {
        return copies.sync();
    }

    @GetMapping("/files")
    BackupCopies.Listing files() {
        return copies.list();
    }

    @PostMapping("/files/{name}/restore")
    ImportResult restore(@PathVariable String name) throws IOException {
        Path path = copies.find(name)
                .orElseThrow(() -> new NotFoundException("No backup named \"" + name + "\" in the folder of the copies"));
        return service.importDocument(service.parse(Files.readAllBytes(path)));
    }
}
