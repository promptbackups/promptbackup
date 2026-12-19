package com.kvn.promptstore.chatimport;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Import from VS Code (GitHub Copilot), in Backup &amp; restore: {@code POST /folders} looks at the storage folders that
 * hold chats before importing (JSON); {@code POST} imports one part, the raw request body as the page builds it (see
 * {@link CopilotImportService}).
 */
@RestController
@RequestMapping("/api/import/copilot")
class CopilotImportController {

    private final CopilotImportService service;

    CopilotImportController(CopilotImportService service) {
        this.service = service;
    }

    @PostMapping("/folders")
    CopilotFolders folders(@RequestBody CopilotFolders.Request request) {
        return service.folders(request.folders());
    }

    @PostMapping
    CopilotImportResult importChats(HttpServletRequest request) throws IOException {
        return service.importBatch(request.getInputStream());
    }
}
