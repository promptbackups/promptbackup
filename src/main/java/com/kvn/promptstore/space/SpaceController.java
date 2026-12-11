package com.kvn.promptstore.space;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/space}: what takes up space on this computer (Space used, in Backup &amp; restore). */
@RestController
class SpaceController {

    private final SpaceService service;

    SpaceController(SpaceService service) {
        this.service = service;
    }

    @GetMapping("/api/space")
    SpaceUsed space() {
        return service.spaceUsed();
    }
}
