package com.kvn.promptstore.attachment;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Duration;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Upload: {@code POST /api/attachments?filename=…&sourceUrl=…} with the raw file as the body and its type as
 * Content-Type → 201 (new) or 200 (already stored) with the {@link Attachment}. Download:
 * {@code GET /api/attachments/<id>[/<any name>]}, with range requests (video seeking).
 */
@RestController
class AttachmentController {

    /**
     * A served file never runs as a page of this origin (an SVG opened in its own tab could otherwise script the API):
     * no scripts, sandboxed, no type sniffing.
     */
    static final String CSP = "default-src 'none'; img-src 'self' data:; media-src 'self'; style-src 'unsafe-inline'; "
            + "sandbox";

    private final AttachmentService service;

    AttachmentController(AttachmentService service) {
        this.service = service;
    }

    @PostMapping("/api/attachments")
    ResponseEntity<Attachment> upload(HttpServletRequest request, @RequestParam(required = false) String filename,
            @RequestParam(required = false) String sourceUrl) throws IOException {
        AttachmentService.Stored stored = service.store(request.getInputStream(), request.getContentLengthLong(),
                request.getContentType(), filename, sourceUrl);
        return ResponseEntity.status(stored.created() ? HttpStatus.CREATED : HttpStatus.OK).body(stored.attachment());
    }

    /** The file, sent as it is read from the database a chunk at a time ({@link StoredFile}), whole or in ranges. */
    @GetMapping({"/api/attachments/{id}", "/api/attachments/{id}/{name}"})
    ResponseEntity<Resource> download(@PathVariable String id) {
        StoredFile file = service.open(id)
                .orElseThrow(() -> new NotFoundException("This image, video or audio file (" + id + ") isn't stored in PromptBackup"));
        Attachment a = file.attachment();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(a.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(a.filename()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", CSP)
                .body(file);
    }
}
