package com.kvn.promptstore.sync;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The desktop's "Sync to cloud" settings. */
@RestController
@RequestMapping("/api/sync")
@Profile("!cloud")
class SyncController {

    record Settings(boolean enabled, String url, String token) {
    }

    private final SyncService sync;
    private final SyncSignIn signIn;

    SyncController(SyncService sync, SyncSignIn signIn) {
        this.sync = sync;
        this.signIn = signIn;
    }

    /** The cloud page the browser should open to sign in. */
    @PostMapping("/signin")
    Map<String, String> signIn(HttpServletRequest request) {
        return Map.of("url", signIn.start(request.getServerName(), request.getServerPort()));
    }

    /** Where the cloud sends the browser back. Guarded by the state of the sign-in this app started. */
    @GetMapping("/callback")
    ResponseEntity<Void> callback(@RequestParam(required = false) String code,
            @RequestParam(required = false) String state) {
        String result = signIn.finish(code, state) ? "done" : "failed";
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/?signin=" + result)).build();
    }

    record Confirm(String email) {
    }

    /** {@code email}: the account the person was shown. */
    @PostMapping("/confirm")
    SyncStatus confirm(@RequestBody Confirm shown) {
        sync.confirm(shown.email());
        sync.syncNow();
        return sync.status();
    }

    @PostMapping("/signout")
    SyncStatus signOut() {
        sync.signOut();
        return sync.status();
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
