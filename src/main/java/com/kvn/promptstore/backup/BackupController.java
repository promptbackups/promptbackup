package com.kvn.promptstore.backup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import com.kvn.promptstore.backup.BackupDocument.ImportResult;
import com.kvn.promptstore.backup.BackupFiles.BackupFile;
import com.kvn.promptstore.web.NotFoundException;

/** Export / import (merge restore) and the backup files on disk. */
@RestController
@RequestMapping("/api/backup")
class BackupController {

    static final MediaType GZIP = MediaType.parseMediaType("application/gzip");

    private final BackupService service;
    private final BackupFiles files;
    private final BackupCopies copies;

    BackupController(BackupService service, BackupFiles files, BackupCopies copies) {
        this.service = service;
        this.files = files;
        this.copies = copies;
    }

    record FilesView(String directory, String schedule, List<BackupFile> files) {
    }

    /** A backup written by Back up now, and how its copy went ({@code copies}: null when no folder was chosen). */
    record Written(String name, long size, Instant createdAt, BackupCopies.Status copies) {
    }

    @GetMapping("/export")
    ResponseEntity<byte[]> export() {
        String name = "promptbackup-" + LocalDateTime.now().format(BackupFiles.STAMP) + ".json.gz";
        return download(name, service.exportGzip());
    }

    @PostMapping("/import")
    ImportResult importFile(@RequestBody(required = false) byte[] body) { // an empty file gets its own message
        return service.importDocument(service.parse(body));
    }

    @PostMapping("/run")
    @ResponseStatus(HttpStatus.CREATED)
    Written run() throws IOException {
        BackupFile file = files.run();
        // its copy is made on the copies' own thread: waited for a little while at most (copying: still under way)
        return new Written(file.name(), file.size(), file.createdAt(), copies.afterBackup(file.name()));
    }

    @GetMapping("/files")
    FilesView list() throws IOException {
        return new FilesView(files.directory().toString(), files.schedule(), files.list());
    }

    /** Only the user deletes backups (nothing is deleted automatically); only backup files can be deleted. */
    @DeleteMapping("/files/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String name) throws IOException {
        if (!files.delete(name)) {
            throw notFound(name);
        }
    }

    @GetMapping("/files/{name}")
    ResponseEntity<byte[]> file(@PathVariable String name) throws IOException {
        Path path = files.find(name).orElseThrow(() -> notFound(name));
        return download(name, Files.readAllBytes(path));
    }

    @PostMapping("/files/{name}/restore")
    ImportResult restore(@PathVariable String name) throws IOException {
        Path path = files.find(name).orElseThrow(() -> notFound(name));
        return service.importDocument(service.parse(Files.readAllBytes(path)));
    }

    private static NotFoundException notFound(String name) {
        return new NotFoundException("No backup file named \"" + name + "\"");
    }

    private static ResponseEntity<byte[]> download(String name, byte[] bytes) {
        return ResponseEntity.ok()
                .contentType(GZIP)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString())
                .body(bytes);
    }
}
