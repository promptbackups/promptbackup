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
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;

/** Signing in with a Firebase ID token (signed here with a test key), then managing the account. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"promptstore.cloud.invited=in@b.test,phone@b.test,gone@b.test,old@b.test",
                "promptstore.cloud.firebase-project=demo"})
@ActiveProfiles("cloud")
@Import({TestcontainersConfiguration.class, SignInTest.Keys.class})
class SignInTest {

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
    AccountStore accounts;
    @Autowired
    SessionService sessions;
    @Autowired
    DataSource dataSource;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    TenantJobs jobs;

    private final HttpClient http = HttpClient.newHttpClient();

    private static String idToken(String who, String project, boolean verified, Map<String, Object> more) {
        try {
            var claims = new JWTClaimsSet.Builder().subject("uid-" + who)
                    .issuer("https://securetoken.google.com/" + project).audience(project)
                    .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(600)))
                    .claim("email", who + "@b.test").claim("email_verified", verified);
            more.forEach(claims::claim);
            var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
            jwt.sign(new RSASSASigner(KEY));
            return jwt.serialize();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static String idToken(String who) {
        return idToken(who, "demo", true, Map.of());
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

    private HttpResponse<String> signIn(String token) throws Exception {
        return send("POST", "/api/session", "{\"idToken\":\"" + token + "\"}");
    }

    private String cookie(String who) throws Exception {
        var response = signIn(idToken(who));
        assertThat(response.statusCode()).isEqualTo(204);
        String set = response.headers().firstValue("set-cookie").orElseThrow();
        assertThat(set).contains("HttpOnly", "SameSite=Strict", "Secure");
        return set.substring(0, set.indexOf(';'));
    }

    @Test
    void onlyAVerifiedInvitedAddressWithARealTokenGetsIn() throws Exception {
        assertThat(signIn(idToken("stranger")).statusCode()).isEqualTo(403);
        assertThat(signIn(idToken("in", "demo", false, Map.of())).statusCode()).isEqualTo(403);
        assertThat(signIn(idToken("in", "other-project", true, Map.of())).statusCode()).isEqualTo(401);
        assertThat(signIn("junk").statusCode()).isEqualTo(401);
    }

    @Test
    void theSessionReachesTheAppAndSignOutEndsIt() throws Exception {
        String cookie = cookie("in");

        assertThat(send("GET", "/api/workspaces", null, "Cookie", cookie).statusCode()).isEqualTo(200);
        assertThat(send("DELETE", "/api/session", null, "Cookie", cookie).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/api/workspaces", null, "Cookie", cookie).statusCode()).isEqualTo(401);
    }

    @Test
    void aTokenIsMadeListedUsedAndRevokedButCannotManageTheAccount() throws Exception {
        String cookie = cookie("in");

        var made = send("POST", "/api/account/tokens", "{\"name\":\"laptop\"}", "Cookie", cookie);
        var token = Pattern.compile("\"token\":\"(pbk_[^\"]+)\"").matcher(made.body());
        assertThat(token.find()).isTrue();
        String bearer = "Bearer " + token.group(1);

        var account = send("GET", "/api/account", null, "Cookie", cookie).body();
        assertThat(account).contains("in@b.test", "laptop").doesNotContain(token.group(1));
        assertThat(send("GET", "/api/workspaces", null, "Authorization", bearer).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/api/account", null, "Authorization", bearer).statusCode()).isEqualTo(401);

        var id = Pattern.compile("\"tokens\":\\[\\{\"id\":(\\d+)").matcher(account);
        assertThat(id.find()).isTrue();
        assertThat(send("DELETE", "/api/account/tokens/" + id.group(1), null, "Cookie", cookie).statusCode())
                .isEqualTo(204);
        assertThat(send("GET", "/api/workspaces", null, "Authorization", bearer).statusCode()).isEqualTo(401);
    }

    @Test
    void theMobileNumberComesOnlyFromMyOwnVerifiedToken() throws Exception {
        String cookie = cookie("phone");
        var mine = Map.<String, Object>of("phone_number", "+919999999999");

        assertThat(send("PUT", "/api/account/phone",
                "{\"idToken\":\"" + idToken("in", "demo", true, mine) + "\"}", "Cookie", cookie).statusCode())
                .isEqualTo(403);
        assertThat(send("PUT", "/api/account/phone",
                "{\"idToken\":\"" + idToken("phone") + "\"}", "Cookie", cookie).statusCode()).isEqualTo(400);
        assertThat(send("PUT", "/api/account/phone",
                "{\"idToken\":\"" + idToken("phone", "demo", true, mine) + "\"}", "Cookie", cookie).statusCode())
                .isEqualTo(204);
        assertThat(send("GET", "/api/account", null, "Cookie", cookie).body()).contains("+919999999999");
    }

    @Test
    void myDataDownloadsAndDeletingTheAccountRemovesItAll() throws Exception {
        String cookie = cookie("gone");
        send("POST", "/api/prompts", "{\"workspace\":\"w\",\"prompt\":\"q\",\"response\":\"a\"}", "Cookie", cookie);

        var export = send("GET", "/api/account/export", null, "Cookie", cookie);
        assertThat(export.statusCode()).isEqualTo(200);
        assertThat(export.headers().firstValue("content-disposition")).isPresent();

        assertThat(send("DELETE", "/api/account", null, "Cookie", cookie).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/api/workspaces", null, "Cookie", cookie).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/workspaces", null, "Cookie", cookie("gone")).body()).isEqualTo("[]");
    }

    /** A sign-in outlives an upgrade: the account page may be the first thing asked of an account afterwards. */
    @ParameterizedTest
    @ValueSource(strings = {"/api/account/export", "/api/account/billing"})
    void theAccountPageBringsAnAccountFromBeforeAnUpgradeUpToDate(String path) throws Exception {
        long id = accountFromBeforeAnUpgrade();

        var answer = send("GET", path, null, "Cookie", SessionService.COOKIE + "=" + sessions.start(id));

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(upToDate(id)).isTrue();
    }

    /** So may the background jobs, for someone who has not been back since. */
    @Test
    void theBackgroundJobsBringAnAccountFromBeforeAnUpgradeUpToDate() {
        long id = accountFromBeforeAnUpgrade();

        jobs.run();

        assertThat(upToDate(id)).isTrue();
    }

    private long accountFromBeforeAnUpgrade() {
        long id = accounts.signedIn("uid-old-" + UUID.randomUUID(), "old@b.test").id();
        String schema = AccountSchemas.name(id);
        Tenant.run(schema, () -> Flyway.configure().dataSource(dataSource).schemas(schema)
                .locations("classpath:db/migration", "classpath:released/cloud-88f557d").target("46").load().migrate());
        return id;
    }

    private boolean upToDate(long id) {
        return jdbc.sql("""
                select count(*) from information_schema.columns
                where table_schema = ? and table_name = 'prompt_entry' and column_name = 'sync_made'""")
                .param(AccountSchemas.name(id)).query(Long.class).single() == 1;
    }

    /** A method a page, or the website's question, does not take is refused: not an error of ours. */
    @Test
    void anUnknownMethodWithoutAnAccountIsRefused() throws Exception {
        for (String method : new String[] {"POST", "PUT", "PATCH", "DELETE"}) {
            assertThat(send(method, "/api/cloud-account", "{}").statusCode()).as(method).isEqualTo(405);
        }
        assertThat(send("POST", "/signin.html", "a=b").statusCode()).isEqualTo(405);
    }

    @Test
    void thePagesSayWhatIsRemovedAndWhatTheDownloadLeavesOut() throws Exception {
        assertThat(send("GET", "/signin.html", null).body()).contains("The keys and passwords PromptBackup "
                + "recognises are removed from chats before they are stored. The check can miss some.");
        assertThat(send("GET", "/profile.html", null).body())
                .contains("It leaves out Recently deleted and the Read by AI tools list.");
    }

    /** The account page draws its connect steps with a module of its own and one of the app's: both must be served. */
    @Test
    void everyModuleTheAccountPageImportsIsServedAsJavaScript() throws Exception {
        var script = send("GET", "/profile.js", null).body();
        var imports = Pattern.compile("from \"(/[^\"]+)\"").matcher(script).results().map(m -> m.group(1)).toList();

        assertThat(imports).contains("/connect-tools.js", "/tool-guide.js");
        for (String path : imports) {
            var module = send("GET", path, null);
            assertThat(module.statusCode()).as(path).isEqualTo(200);
            // a browser runs a module only when its type says JavaScript, as the answer also says nosniff
            assertThat(module.headers().firstValue("content-type").orElse("")).as(path).contains("javascript");
        }
    }

    @Test
    void theAppPageAsksSignedOutVisitorsToSignIn() throws Exception {
        var page = send("GET", "/", null);
        assertThat(page.statusCode()).isEqualTo(302);
        assertThat(page.headers().firstValue("location")).contains("/signin.html");
        assertThat(send("GET", "/signin.html", null).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/", null, "Cookie", cookie("in")).body()).contains("<html");
    }
}
