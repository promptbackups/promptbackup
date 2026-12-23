package com.kvn.promptstore.sync;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The desktop's "Sync to cloud" settings. */
@RestController
@RequestMapping("/api/sync")
@Profile("!cloud")
class SyncController {

    record Settings(boolean enabled, String url, String token) {
    }

    private final SyncService sync;

    SyncController(SyncService sync) {
        this.sync = sync;
    }

    @GetMapping
    SyncStatus status() {
        return sync.status();
    }

    @PutMapping
    SyncStatus configure(@RequestBody Settings settings) {
        sync.configure(settings.enabled(), settings.url(), settings.token());
        return sync.status();
    }

    @PostMapping("/now")
    SyncStatus now() {
        sync.syncNow();
        return sync.status();
    }

    @PostMapping("/remove-copy")
    SyncStatus removeCopy() {
        sync.removeCloudCopy();
        return sync.status();
    }
}
