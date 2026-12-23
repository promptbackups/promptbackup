package com.kvn.promptstore.sync;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.support.RestartLoops;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * With sync off the app sends nothing at all, and what is too big to send is said so without being read into memory.
 * The app's own {@link SyncService} against a server that counts every request it gets.
 */
class SyncQuietTest extends ApiTestSupport {

    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private HttpServer cloud;
    private String url;

    @Autowired
    SyncService sync;

    @BeforeEach
    void cloud() throws IOException {
        forget();
        cloud = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        cloud.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(exchange.getRequestMethod() + " " + path + " " + body);
            byte[] answer = (path.equals("/api/sync/plan") ? "{}" : "{\"done\":[],\"failed\":[]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        cloud.start();
        url = "http://127.0.0.1:" + cloud.getAddress().getPort();
        postJson("/api/prompts", java.util.Map.of("workspace", "quiet", "prompt", "stays here", "response", "a"));
    }

    @AfterEach
    void forget() {
        if (cloud != null) {
            cloud.stop(0);
        }
        jdbc.sql("delete from sync_sent").update();
        jdbc.sql("delete from sync_setting").update();
        jdbc.sql("delete from prompt_entry where prompt like 'quiet-big-%'").update();
    }

    private void everythingTheAppDoesOnItsOwn() {
        sync.onTheClock();
        sync.syncNow();
        sync.status();
    }

    @Test
    void offWithAnAddressAndATokenSavedSendsNothing() {
        sync.configure(false, url, "pbk_x");

        everythingTheAppDoesOnItsOwn();

        assertThat(requests).isEmpty();
    }

    @Test
    void signedInButNotConfirmedSendsNothing() {
        sync.signedIn(url, "pbk_x", "a@b.test");

        everythingTheAppDoesOnItsOwn();

        assertThat(requests).isEmpty();
        assertThat(sync.status().enabled()).isFalse();
    }

    @Test
    void turnedOffAfterSyncingSendsNothingMore() {
        sync.configure(true, url, "pbk_x");
        sync.syncNow();
        assertThat(requests).isNotEmpty();
        sync.configure(false, url, null);
        int before = requests.size();
        postJson("/api/prompts", java.util.Map.of("workspace", "quiet", "prompt", "written afterwards", "response", "a"));

        everythingTheAppDoesOnItsOwn();

        assertThat(requests).hasSize(before);
    }

    /** Sync reads every chat, so it is paused with the other such jobs after a restart loop (RestartLoop). */
    @Test
    void afterARestartLoopSyncWaitsToBeAskedFor(@TempDir Path dir) throws IOException {
        sync.configure(true, url, "pbk_x");
        var paused = new SyncService(jdbc, RestartLoops.paused(dir));

        paused.onTheClock();
        assertThat(requests).as("its own clock").isEmpty();

        paused.syncNow();
        assertThat(requests).as("asked for by hand").anyMatch(r -> r.contains("stays here"));
    }

    @Test
    void aChatTooLargeToSendIsNamedAndTheRestGoes() {
        String big = "quiet-big-" + "x".repeat(7 * 1024 * 1024);
        jdbc.sql("insert into workspace(name) values ('quiet') on conflict do nothing").update();
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash)
                select id, ?, 'a', encode(sha256(convert_to(?, 'UTF8')), 'hex') from workspace where name = 'quiet'""")
                .params(big, big).update();
        sync.configure(true, url, "pbk_x");

        sync.syncNow();

        assertThat(sync.status().lastError()).isEqualTo("A chat in \"quiet\" is too large to sync.");
        assertThat(requests).anyMatch(r -> r.contains("stays here"));
        assertThat(requests).noneMatch(r -> r.contains("quiet-big-"));
    }
}
