package com.kvn.promptstore.recap;

import java.time.Year;
import java.time.ZoneId;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.kvn.promptstore.web.BadRequestException;

/** "Your 2026 in AI chats": a year of chats, counted on this PC. */
@RestController
class RecapController {

    private final RecapService service;

    RecapController(RecapService service) {
        this.service = service;
    }

    /** The recap of {@code year} (default: this year), of one workspace when {@code workspaceId} is given. */
    @GetMapping("/api/recap")
    Recap recap(@RequestParam(required = false) String year, @RequestParam(required = false) Long workspaceId) {
        return service.recap(year(year), workspaceId);
    }

    static int year(String value) {
        if (value == null || value.isBlank()) {
            return Year.now(ZoneId.systemDefault()).getValue();
        }
        String v = value.strip();
        if (v.matches("\\d{1,4}") && Integer.parseInt(v) >= 1) {
            return Integer.parseInt(v);
        }
        throw new BadRequestException("Invalid year \"" + value + "\" (use a year from 1 to 9999, for example 2026)");
    }
}
