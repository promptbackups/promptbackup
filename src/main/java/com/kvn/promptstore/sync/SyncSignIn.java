package com.kvn.promptstore.sync;

import com.kvn.promptstore.web.BadRequestException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * "Sign in": the browser goes to the cloud, the person approves this computer there, and comes back to this computer
 * with a one-time code that is traded for a token (authorization code with PKCE; docs/adr/0010). Nothing is sent to the
 * cloud by this app until the person comes back, and no chats until they confirm.
 */
@Service
@Profile("!cloud")
public class SyncSignIn {

    private static final Logger log = LoggerFactory.getLogger(SyncSignIn.class);
    private static final Duration WAIT = Duration.ofMinutes(10);
    /** A Kubernetes Deployment's pod (its suffixes have no vowels), or a Docker container's 12-digit hex id. */
    private static final Pattern MADE_UP_NAME = Pattern.compile(
            ".+-[bcdfghjklmnpqrstvwxz2456789]{6,10}-[bcdfghjklmnpqrstvwxz2456789]{5}|[0-9a-f]{12}");
    private static final String IN_A_CONTAINER = "promptbackups.com";

    private record Pending(String state, String verifier, String cloud, Instant until) {
    }

    private final SyncService sync;
    private final String defaultCloud;
    private final SecureRandom random = new SecureRandom();
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private Pending pending;

    @Autowired
    public SyncSignIn(SyncService sync,
            @Value("${promptstore.sync.cloud-url:https://app.promptbackups.com}") String defaultCloud) {
        this.sync = sync;
        this.defaultCloud = defaultCloud;
    }

    /** The configured cloud, the only one a sign-in ever goes to. */
    String cloud() {
        return SyncService.address(defaultCloud);
    }

    /**
     * The cloud page to open. {@code host} and {@code port} are where the browser reaches this app; only this computer's
     * two names are passed on, so the cloud can never be told to send the code elsewhere. What it needs travels after
     * the {@code #}, which the browser does not send to any server.
     */
    public synchronized String start(String host, int port) {
        String cloud = cloud();
        pending = new Pending(secret(), secret(), cloud, Instant.now().plus(WAIT));
        return cloud + "/connect.html#challenge=" + challenge(pending.verifier()) + "&state=" + pending.state()
                + "&host=" + ("localhost".equalsIgnoreCase(host) ? "localhost" : "127.0.0.1") + "&port=" + port
                + "&name=" + URLEncoder.encode(computerName(System::getenv), StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** The browser is back. False when this isn't the sign-in that was started, or the cloud turned the code down. */
    public synchronized boolean finish(String code, String state) {
        Pending mine = pending;
        if (mine == null || code == null || !mine.state().equals(state) || Instant.now().isAfter(mine.until())) {
            return false;
        }
        pending = null;
        var request = HttpRequest.newBuilder(URI.create(mine.cloud() + "/api/desktop/token"))
                .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                        Map.of("code", code, "verifier", mine.verifier()))))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("The cloud did not accept the sign-in: {}", response.statusCode());
                return false;
            }
            JsonNode answer = json.readTree(response.body());
            sync.signedIn(mine.cloud(), answer.path("token").asString(), answer.path("email").asString());
            return true;
        } catch (IOException | tools.jackson.core.JacksonException | BadRequestException e) {
            log.warn("The sign-in could not be finished: {}", e.toString());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private String secret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * As Windows or the shell names this computer: shown on the approval page and the account's token list. Kubernetes
     * and Docker make names up, which mean nothing to a person, so those are shown as {@link #IN_A_CONTAINER}.
     */
    static String computerName(UnaryOperator<String> environment) {
        for (String variable : new String[] {"COMPUTERNAME", "HOSTNAME"}) {
            String name = environment.apply(variable);
            if (name != null && !name.isBlank()) {
                return MADE_UP_NAME.matcher(name.strip()).matches() ? IN_A_CONTAINER : name.strip();
            }
        }
        return "this computer";
    }
}
