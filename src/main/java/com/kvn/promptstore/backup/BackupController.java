package com.kvn.promptstore.backup;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import com.kvn.promptstore.backup.BackupDocument.ImportResult;
import com.kvn.promptstore.backup.BackupFiles.BackupFile;
import com.kvn.promptstore.web.NotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Export / import (merge restore) and the backup files on disk. */
@RestController
@RequestMapping("/api/backup")
class BackupController {

    private static final Logger log = LoggerFactory.getLogger(BackupController.class);

    static final MediaType GZIP = MediaType.parseMediaType("application/gzip");

    private final BackupService service;
    private final BackupFiles files;
    private final BackupCopies copies;

    BackupController(BackupService service, BackupFiles files, BackupCopies copies) {
        this.service = service;
        this.files = files;
        this.copies = copies;
    }

    /** {@code failure}: why the last backup failed, until one is written again; {@code null} when it didn't. */
    record FilesView(String directory, String schedule, List<BackupFile> files, BackupFiles.Failure failure) {
    }

    /** A backup written by Back up now, and how its copy went ({@code copies}: null when no folder was chosen). */
    record Written(String name, long size, Instant createdAt, BackupCopies.Status copies) {
    }

    /**
     * A backup made now, written to the browser as it is made (never whole in memory). When it fails before any of it
     * was sent, the answer is an error, not a file; once part of it is on its way, the server ends the connection
     * (the backup is left unfinished: see {@link BackupService#writeGzip}), so the browser says the download failed.
     */
    @GetMapping("/export")
    void export(@RequestHeader(name = "Sec-Fetch-Site", required = false) String site, HttpServletResponse response)
            throws IOException {
        ownPageOnly(site, "Download export");
        String name = "promptbackup-" + LocalDateTime.now().format(BackupFiles.STAMP) + ".json.gz";
        response.setContentType(GZIP.toString());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition(name));
        try {
            service.writeGzip(response.getOutputStream());
        } catch (IOException | RuntimeException | Error e) {
            if (!response.isCommitted()) {
                response.reset(); // nothing was sent: answered as an error, not offered as a file
            }
            throw e;
        }
    }

    /**
     * An export chosen under Restore from a file: written to the backups folder as it comes in (never whole in
     * memory, whatever its size), restored from there and deleted. An empty file gets its own message.
     */
    @PostMapping("/import")
    ImportResult importFile(HttpServletRequest request) throws IOException {
        try (TempFile upload = files.spool(request.getInputStream(), request.getContentLengthLong())) {
            return service.restore(upload::reader, Long.MAX_VALUE, files.scratch());
        }
    }

    /**
     * Back up now: 201 with the backup written, else the plain words Backup & restore says the failure in from then
     * on, at once (507 for a full drive, 503 for memory or the database, else 500).
     */
    @PostMapping("/run")
    ResponseEntity<?> run() throws IOException {
        BackupFile file;
        try {
            file = files.run();
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            BackupFiles.Failure failure = files.failure();
            if (failure == null) {
                throw e;
            }
            return failed(failure, e);
        }
        // its copy is made on the copies' own thread: waited for a little while at most (copying: still under way)
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new Written(file.name(), file.size(), file.createdAt(), copies.afterBackup(file.name())));
    }

    private static ResponseEntity<ProblemDetail> failed(BackupFiles.Failure failure, Throwable e) {
        HttpStatus status = switch (failure.reason()) {
            case "disk_full" -> HttpStatus.INSUFFICIENT_STORAGE;
            case "memory", "database", "database_memory" -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        if (status == HttpStatus.INTERNAL_SERVER_ERROR || failure.reason().endsWith("memory")) {
            log.error("Back up now failed", e);
        } else {
            log.warn("Back up now failed: {}", failure.detail());
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "The backup failed. " + failure.detail());
        problem.setTitle(switch (failure.reason()) {
            case "disk_full" -> "Not enough space";
            case "memory" -> "Out of memory";
            case "database" -> "Database unavailable";
            case "database_memory" -> "Database out of memory";
            default -> "Backup failed";
        });
        return ResponseEntity.status(status).body(problem);
    }

    @GetMapping("/files")
    FilesView list() throws IOException {
        return new FilesView(files.directory().toString(), files.schedule(), files.list(), files.failure());
    }

    /** Only the user deletes backups (nothing is deleted automatically); only backup files can be deleted. */
    @DeleteMapping("/files/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String name) throws IOException {
        if (!files.delete(name)) {
            throw notFound(name);
        }
    }

    /** A backup file as it is on disk, read as it is sent. */
    @GetMapping("/files/{name}")
    ResponseEntity<Resource> file(@RequestHeader(name = "Sec-Fetch-Site", required = false) String site,
            @PathVariable String name) {
        ownPageOnly(site, "Download next to it");
        Path path = files.find(name).orElseThrow(() -> notFound(name));
        return ResponseEntity.ok()
                .contentType(GZIP)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition(name))
                .body(new FileSystemResource(path));
    }

    /**
     * A backup file of the backups folder, read as it is restored (twice: see {@link BackupService#restore}), through
     * the one channel opened here, so both reads are of the same file.
     */
    @PostMapping("/files/{name}/restore")
    ImportResult restore(@PathVariable String name) throws IOException {
        Path path = files.find(name).orElseThrow(() -> notFound(name));
        try (FileChannel backup = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            return service.restore(() -> TempFile.from(backup), Long.MAX_VALUE, files.scratch());
        } catch (NoSuchFileException e) {
            throw notFound(name);
        }
    }

    /**
     * A 403 for a download asked by a link on another site ({@code Sec-Fetch-Site: cross-site}): a browser sends no
     * Origin for a download, so the local-origin guard can't tell; the page's own links, an address typed in and tools
     * that send no such header pass. {@code choose}: the words of the page's link.
     */
    private static void ownPageOnly(String site, String choose) {
        if ("cross-site".equalsIgnoreCase(site)) {
            ProblemDetail refused = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "A backup is downloaded only "
                    + "from PromptBackup's own page: open PromptBackup on this computer and choose " + choose
                    + " under Backup & restore.");
            refused.setTitle("Forbidden");
            throw new ErrorResponseException(HttpStatus.FORBIDDEN, refused, null);
        }
    }

    private static NotFoundException notFound(String name) {
        return new NotFoundException("No backup file named \"" + name + "\"");
    }

    private static String disposition(String name) {
        return ContentDisposition.attachment().filename(name).build().toString();
    }
}
