package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.web.BadRequestException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Claude Code sessions kept automatically: {@code POST /sessions} takes one session file (the raw request body, as
 * Claude Code wrote it) from the SessionEnd hook; {@code /keeping} is the line and the switch in Backup & restore.
 */
@RestController
@RequestMapping("/api/claude-code")
class ClaudeCodeKeepingController {

    private final ClaudeCodeKeepingService service;

    ClaudeCodeKeepingController(ClaudeCodeKeepingService service) {
        this.service = service;
    }

    @PostMapping("/sessions")
    ChatImportResult keep(@RequestParam(required = false) String round, HttpServletRequest request) throws IOException {
        return service.keep(request.getInputStream(), round);
    }

    @GetMapping("/keeping")
    ClaudeCodeKeeping status() {
        return service.status();
    }

    @PutMapping("/keeping")
    ClaudeCodeKeeping turn(@RequestBody Turn body) {
        if (body == null || body.turnedOff() == null) {
            throw new BadRequestException("Say whether keeping is turned off: {\"turnedOff\": true} or false");
        }
        return service.turn(body.turnedOff());
    }

    @PostMapping("/keeping/connected")
    ClaudeCodeKeeping connected() {
        return service.connected();
    }

    @PostMapping("/keeping/hook-removed")
    ClaudeCodeKeeping hookRemoved() {
        return service.hookRemoved();
    }

    record Turn(Boolean turnedOff) {
    }
}
