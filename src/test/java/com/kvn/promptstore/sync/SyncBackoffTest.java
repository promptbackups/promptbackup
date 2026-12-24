package com.kvn.promptstore.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.kvn.promptstore.support.RestartLoop;

import com.kvn.promptstore.ApiTestSupport;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A desktop against a cloud that says no: it stops pushing new chats for a while, and still hears the news. */
class SyncBackoffTest extends ApiTestSupport {

    private final List<String> posted = Collections.synchronizedList(new ArrayList<>());
    private volatile int status = 200;
    private volatile boolean room;
    private HttpServer cloud;
    private SyncService sync;

    @BeforeEach
    void cloud() throws IOException {
        jdbc.sql("delete from sync_sent").update();
        jdbc.sql("delete from sync_setting").update();
        cloud = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        cloud.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int code = 200;
            String answer;
            if (path.equals("/api/sync/plan")) {
                answer = "{\"paymentFailed\":true,\"room\":" + room + "}";
            } else {
                posted.add(body);
                code = status;
                var ids = Pattern.compile("\"id\":\"([0-9a-f-]{36})\"").matcher(body);
                var failed = new ArrayList<String>();
                while (ids.find()) {
                    failed.add("{\"id\":\"" + ids.group(1) + "\",\"message\":\"No room\",\"code\":\"chat_limit\"}");
                }
                answer = code == 200 ? "{\"done\":[],\"failed\":[" + String.join(",", failed) + "]}"
                        : "{\"detail\":\"Refused\"}";
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        cloud.start();
        sync = new SyncService(jdbc, mock(RestartLoop.class));
        postJson("/api/prompts", java.util.Map.of("workspace", "w", "prompt", "new one", "response", "a"));
        sync.configure(true, "http://127.0.0.1:" + cloud.getAddress().getPort(), "pbk_x");
    }

    @AfterEach
    void off() {
        cloud.stop(0);
        jdbc.sql("delete from sync_sent").update();
        jdbc.sql("delete from sync_setting").update();
    }

    @Test
    void afterAFullPlanNewChatsWaitUnlessAskedForNow() {
        sync.onTheClock();
        sync.onTheClock();
        sync.onTheClock();

        assertThat(posted).hasSize(1);
        assertThat(sync.status().lastError()).contains("in your cloud account", "Recently deleted there",
                "/profile.html", "deleting them on this PC does not make room");
        assertThat(sync.status().pending()).isEqualTo(1);
        sync.syncNow();
        assertThat(posted).hasSize(2);
    }

    @Test
    void asSoonAsTheCloudHasRoomAgainTheClockSendsThem() {
        sync.onTheClock();
        sync.onTheClock();
        assertThat(posted).hasSize(1);

        room = true; // upgraded, or emptied in the cloud
        sync.onTheClock();

        assertThat(posted).hasSize(2);
    }

    /** It is noted as posted, but the cloud may not have it: with the plan full it waits like any new chat. */
    @Test
    void aChatWhoseUploadNeverGotAnAnswerIsStillHeldBackAsNew() {
        status = 500;
        sync.syncNow();
        sync.configure(true, "http://127.0.0.1:" + cloud.getAddress().getPort(), "pbk_other"); // everything again
        status = 200; // and now the plan is full

        sync.onTheClock();
        sync.onTheClock();

        assertThat(posted).hasSize(2);
        assertThat(sync.status().pending()).isEqualTo(1);
    }

    @Test
    void thePaymentNewsArrivesEvenWhenSendingFails() {
        status = 413;

        sync.syncNow();

        assertThat(sync.status().lastError()).isEqualTo("Refused");
        assertThat(sync.status().fixPaymentUrl()).endsWith("/profile.html");
    }
}
