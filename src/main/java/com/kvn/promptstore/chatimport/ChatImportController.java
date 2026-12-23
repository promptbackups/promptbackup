package com.kvn.promptstore.chatimport;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Import a ChatGPT or Claude.ai history download: the file (the .zip as downloaded, or its conversations JSON) is
 * the raw request body, read as a stream so its size doesn't matter.
 */
@RestController
@RequestMapping("/api/import")
class ChatImportController {

    private final ChatImportService service;

    ChatImportController(ChatImportService service) {
        this.service = service;
    }

    @PostMapping("/chats")
    ChatImportResult importChats(@RequestParam(required = false) String workspace, HttpServletRequest request)
            throws IOException {
        return service.importFile(request.getInputStream(), request.getContentLengthLong(), workspace);
    }
}
