package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.web.BadRequestException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Import a ChatGPT or Claude.ai history download: the file (the .zip as downloaded, or its conversations JSON) is
 * the raw request body, read as a stream so its size doesn't matter.
 */
@RestController
@RequestMapping("/api/import")
class ChatImportController {

    /** The most files one upload holds, and the most bytes of the line that names them. */
    private static final int MAX_PARTS = 500;
    private static final int MAX_HEADER = 1 << 18;
    private static final String NOT_PARTS = "Choose all the .zip parts of one ChatGPT download (at most " + MAX_PARTS
            + " files).";

    private final ChatImportService service;
    private final JsonMapper json;

    ChatImportController(ChatImportService service, JsonMapper json) {
        this.service = service;
        this.json = json;
    }

    @PostMapping("/chats")
    ChatImportResult importChats(@RequestParam(required = false) String workspace, HttpServletRequest request)
            throws IOException {
        return service.importFile(request.getInputStream(), request.getContentLengthLong(), workspace);
    }

    /**
     * The .zip parts of one ChatGPT download, chosen together. The body starts with a line of JSON,
     * {@code {"files":[{"name":"…","size":123},…]}}, and holds the files one after another after it.
     */
    @PostMapping("/chats/parts")
    ChatImportResult importParts(@RequestParam(required = false) String workspace, HttpServletRequest request)
            throws IOException {
        InputStream body = request.getInputStream();
        return service.importParts(body, uploads(body), workspace);
    }

    private List<ChatImportService.Upload> uploads(InputStream body) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int b = body.read(); b != '\n'; b = body.read()) {
            if (b < 0 || line.size() >= MAX_HEADER) {
                throw new BadRequestException(NOT_PARTS);
            }
            line.write(b);
        }
        List<ChatImportService.Upload> uploads = new ArrayList<>();
        try {
            long total = 0;
            for (JsonNode file : json.readTree(line.toByteArray()).path("files").values()) {
                String name = ChatGptExport.text(file.get("name"));
                JsonNode size = file.get("size");
                if (name == null || size == null || !size.isIntegralNumber() || !size.canConvertToLong()
                        || size.asLong() < 0 || uploads.size() >= MAX_PARTS) {
                    throw new BadRequestException(NOT_PARTS);
                }
                total = Math.addExact(total, size.asLong());
                uploads.add(new ChatImportService.Upload(name, size.asLong()));
            }
        } catch (JacksonException | ArithmeticException e) {
            throw new BadRequestException(NOT_PARTS);
        }
        if (uploads.isEmpty()) {
            throw new BadRequestException(NOT_PARTS);
        }
        return uploads;
    }
}
