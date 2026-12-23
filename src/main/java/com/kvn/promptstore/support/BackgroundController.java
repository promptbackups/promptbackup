package com.kvn.promptstore.support;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Whether PromptBackup's background work runs, for the page: paused after a restart loop ({@link RestartLoop}). */
@RestController
class BackgroundController {

    /** {@code message}: why the work is paused, in plain words; null while it runs. */
    record Background(boolean paused, String message) {
    }

    private final RestartLoop loop;

    BackgroundController(RestartLoop loop) {
        this.loop = loop;
    }

    @GetMapping("/api/background")
    Background background() {
        return new Background(loop.paused(), loop.message());
    }
}
