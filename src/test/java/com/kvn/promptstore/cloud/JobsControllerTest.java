package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/** The app sleeps when idle, so Cloud Scheduler wakes it to run the hourly jobs; nobody else may. */
class JobsControllerTest {

    private static final String CALLER = "jobs@p.iam.gserviceaccount.com";

    private final AtomicInteger runs = new AtomicInteger();
    private final JwtDecoder google = token -> {
        if (token.equals("forged")) {
            throw new BadJwtException("bad signature");
        }
        return Jwt.withTokenValue(token).header("alg", "RS256")
                .claim("email", token.equals("stranger") ? "other@p.iam.gserviceaccount.com" : CALLER)
                .claim("email_verified", true).build();
    };

    @Test
    void onlyTheSchedulerStartsTheJobs() {
        var jobs = new JobsController(google, CALLER, runs::incrementAndGet);

        for (String header : new String[] {null, "Bearer forged", "Bearer stranger", "Basic x"}) {
            assertThat(jobs.run(header).getStatusCode().value()).isEqualTo(401);
        }
        assertThat(runs).hasValue(0);
        assertThat(jobs.run("Bearer good").getStatusCode().value()).isEqualTo(204);
        assertThat(runs).hasValue(1);
    }

    @Test
    void withNoCallerSetNobodyCan() {
        assertThat(new JobsController(google, "", runs::incrementAndGet).run("Bearer good").getStatusCode().value())
                .isEqualTo(401);
    }

    @Test
    void theTokenMustBeGooglesAndMeantForThisAddress() {
        var check = JobsController.validator("https://x.run.app/internal/jobs");
        var good = Jwt.withTokenValue("t").header("alg", "RS256").issuer("https://accounts.google.com")
                .audience(List.of("https://x.run.app/internal/jobs")).build();
        var other = Jwt.withTokenValue("t").header("alg", "RS256").issuer("https://accounts.google.com")
                .audience(List.of("https://elsewhere")).build();

        assertThat(check.validate(good).hasErrors()).isFalse();
        assertThat(check.validate(other).hasErrors()).isTrue();
    }
}
