package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.TestcontainersConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/** A new account's schema is made once, however many sign-ins and requests arrive at once. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "promptstore.cloud.invited=first@b.test")
@ActiveProfiles("cloud")
@Import(TestcontainersConfiguration.class)
class FirstRequestsTest {

    @LocalServerPort
    int port;
    @Autowired
    AccountStore accounts;
    @Autowired
    TokenService tokens;
    @Autowired
    AccountSchemas schemas;

    @Test
    void signInsAndRequestsTogetherAllSucceed() {
        long id = accounts.signedIn("sub-first", "first@b.test").id();
        String token = tokens.issue(id, "test");
        var http = HttpClient.newHttpClient();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/workspaces"))
                .header("Authorization", "Bearer " + token).build();

        List<CompletableFuture<Integer>> calls = IntStream.range(0, 16)
                .mapToObj(i -> i % 2 == 0
                        ? http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                                .thenApply(HttpResponse::statusCode)
                        // what signing in does with a new account
                        : CompletableFuture.supplyAsync(() -> {
                            schemas.prepare(id);
                            return 200;
                        }))
                .toList();

        assertThat(calls.stream().map(CompletableFuture::join)).containsOnly(200);
    }
}
