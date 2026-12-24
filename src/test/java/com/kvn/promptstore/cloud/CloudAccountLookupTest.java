package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.TestcontainersConfiguration;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;

/**
 * What promptbackups.com asks before it deletes a sign-in (docs/adr/0012): does this person have a cloud account, and
 * can a subscription of theirs still charge? Asking makes nothing, and billing needs no keys to answer.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"promptstore.cloud.invited=member@b.test", "promptstore.cloud.firebase-project=demo"})
@ActiveProfiles("cloud")
@Import({TestcontainersConfiguration.class, CloudAccountLookupTest.Keys.class})
class CloudAccountLookupTest {

    static final RSAKey KEY = newKey();

    private static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).generate();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Keys {
        @Bean
        @Primary
        JwtDecoder testDecoder() throws Exception {
            var decoder = NimbusJwtDecoder.withPublicKey(KEY.toRSAPublicKey()).build();
            decoder.setJwtValidator(FirebaseSignIn.validator("demo"));
            return decoder;
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private final HttpClient http = HttpClient.newHttpClient();

    private static String idToken(String who, String project) {
        try {
            var claims = new JWTClaimsSet.Builder().subject("uid-" + who)
                    .issuer("https://securetoken.google.com/" + project).audience(project)
                    .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(600)))
                    .claim("email", who + "@b.test").claim("email_verified", true);
            var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
            jwt.sign(new RSASSASigner(KEY));
            return jwt.serialize();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private HttpResponse<String> send(String method, String path, String body, String... headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> lookUp(String who) throws Exception {
        return send("GET", "/api/cloud-account", null, "Authorization", "Bearer " + idToken(who, "demo"));
    }

    private HttpResponse<String> lookUpFrom(String address, String token) throws Exception {
        return send("GET", "/api/cloud-account", null, "Authorization", "Bearer " + token, "X-Forwarded-For", address);
    }

    private int signInFrom(String address) throws Exception {
        return send("POST", "/api/session", "{\"idToken\":\"" + idToken("member", "demo") + "\"}",
                "X-Forwarded-For", address).statusCode();
    }

    /** Asks over and over: more than twice the limit, so that a new minute in the middle still leaves one over it. */
    private List<Integer> askOften(String address, String token) throws Exception {
        var statuses = new ArrayList<Integer>();
        for (int i = 0; i < 62; i++) {
            statuses.add(lookUpFrom(address, token).statusCode());
        }
        return statuses;
    }

    /** An account as a sign-in would have made it, also for an address that is no longer invited. */
    private long account(String who) {
        return jdbc.sql("""
                insert into cloud.account(subject, email) values (?, ?)
                on conflict (subject) do update set email = excluded.email returning id""")
                .params("uid-" + who, who + "@b.test").query(Long.class).single();
    }

    private long accounts(String who) {
        return jdbc.sql("select count(*) from cloud.account where subject = ?").param("uid-" + who)
                .query(Long.class).single();
    }

    @Test
    void sayingNoMakesNoAccount() throws Exception {
        var answer = lookUp("nobody");

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo("{\"account\":false,\"paying\":false}");
        // a cached "no" would let the website delete the sign-in of an account made since
        assertThat(answer.headers().firstValue("cache-control")).contains("no-store");
        assertThat(accounts("nobody")).isZero();
    }

    @Test
    void anAccountIsSeenAfterSigningInAndAlsoOffTheInvitationList() throws Exception {
        var signedIn = send("POST", "/api/session", "{\"idToken\":\"" + idToken("member", "demo") + "\"}");
        assertThat(signedIn.statusCode()).isEqualTo(204);
        assertThat(lookUp("member").body()).isEqualTo("{\"account\":true,\"paying\":false}");

        account("uninvited"); // taken off the list: the account and its chats are still there
        assertThat(lookUp("uninvited").body()).isEqualTo("{\"account\":true,\"paying\":false}");
    }

    @Test
    void payingMeansASubscriptionThatCanStillCharge() throws Exception {
        record Case(String who, String status, boolean cancelAtEnd, boolean paying) {
        }
        for (var c : java.util.List.of(new Case("active", "active", false, true),
                new Case("agreed", "authenticated", false, true), new Case("retrying", "pending", false, true),
                new Case("halted", "halted", false, true), new Case("paused", "paused", false, true),
                new Case("ending", "active", true, false), new Case("checkout", "created", false, false),
                new Case("cancelled", "cancelled", true, false), new Case("expired", "expired", false, false),
                new Case("completed", "completed", false, false))) {
            jdbc.sql("""
                    insert into cloud.subscription(id, account_id, status, cancel_at_end) values (?, ?, ?, ?)
                    on conflict (id) do nothing""")
                    .params("sub_" + c.who(), account(c.who()), c.status(), c.cancelAtEnd()).update();

            assertThat(lookUp(c.who()).body()).as(c.who())
                    .isEqualTo("{\"account\":true,\"paying\":" + c.paying() + "}");
        }
    }

    /** Everyone's question comes from the website's one function: a limit by address would let one person stop all. */
    @Test
    void theLimitIsThePersonsNotTheAddresses() throws Exception {
        String function = "203.0.113.7";

        assertThat(askOften(function, idToken("greedy", "demo"))).contains(429).containsOnly(200, 429);

        assertThat(lookUpFrom(function, idToken("patient", "demo")).statusCode()).isEqualTo(200);
        assertThat(signInFrom(function)).isEqualTo(204);
    }

    @Test
    void failedChecksAreLimitedByAddressAndStopNobodyElse() throws Exception {
        String address = "198.51.100.9";

        assertThat(askOften(address, "junk")).contains(429).containsOnly(401, 429);

        // a sign-in that checks out is answered all the same, and signing in has its own count
        assertThat(lookUpFrom(address, idToken("honest", "demo")).statusCode()).isEqualTo(200);
        assertThat(signInFrom(address)).isEqualTo(204);
        // another address has a count of its own
        assertThat(lookUpFrom("198.51.100.10", "junk").statusCode()).isEqualTo(401);
    }

    @Test
    void onlyThePersonsOwnSignInIsAnswered() throws Exception {
        account("private");

        assertThat(send("GET", "/api/cloud-account", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/cloud-account", null, "Authorization", "Bearer junk").statusCode())
                .isEqualTo(401);
        assertThat(send("GET", "/api/cloud-account", null, "Authorization",
                "Bearer " + idToken("private", "other-project")).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/cloud-account?uid=uid-private", null).statusCode()).isEqualTo(401);
    }
}
