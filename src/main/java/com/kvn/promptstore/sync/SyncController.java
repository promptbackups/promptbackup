package com.kvn.promptstore.sync;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The desktop's "Sync to cloud" settings. No caller says where to sync or with what token: both come from a sign-in at
 * the configured cloud. Every POST takes JSON only: a page on another port of this computer can post without asking
 * first, but not JSON.
 */
@RestController
@RequestMapping("/api/sync")
@Profile("!cloud")
class SyncController {

    record Settings(boolean enabled) {
    }

    private final SyncService sync;
    private final SyncSignIn signIn;

    SyncController(SyncService sync, SyncSignIn signIn) {
        this.sync = sync;
        this.signIn = signIn;
    }

    /** With the address sign-in would open where none is saved, so that the page can name another cloud beforehand. */
    private SyncStatus state() {
        SyncStatus status = sync.status();
        return status.url() != null ? status : status.at(signIn.cloud());
    }

    /** The cloud page the browser should open to sign in. */
    @PostMapping(path = "/signin", consumes = MediaType.APPLICATION_JSON_VALUE)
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
    @PostMapping(path = "/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    SyncStatus confirm(@RequestBody Confirm shown) {
        sync.confirm(shown.email());
        sync.syncNow();
        return state();
    }

    @PostMapping(path = "/signout", consumes = MediaType.APPLICATION_JSON_VALUE)
    SyncStatus signOut() {
        sync.signOut();
        return state();
    }

    @GetMapping
    SyncStatus status() {
        return state();
    }

    /** Turns sync on or off. */
    @PutMapping
    SyncStatus configure(@RequestBody Settings settings) {
        sync.configure(settings.enabled(), null, null);
        return state();
    }

    @PostMapping(path = "/now", consumes = MediaType.APPLICATION_JSON_VALUE)
    SyncStatus now() {
        sync.syncNow();
        return state();
    }

    @PostMapping(path = "/remove-copy", consumes = MediaType.APPLICATION_JSON_VALUE)
    SyncStatus removeCopy() {
        sync.removeCloudCopy();
        return state();
    }
}
