package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class TokenServiceTest {

    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    static JdbcClient jdbc;
    static AccountStore accounts;
    static TokenService tokens;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword());
        AccountStore.migrate(dataSource);
        jdbc = JdbcClient.create(dataSource);
        accounts = new AccountStore(jdbc);
        tokens = new TokenService(jdbc);
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Test
    void onlyAHashOfTheTokenIsStored() {
        long id = accounts.signedIn("sub-hash", "a@b.test").id();

        String token = tokens.issue(id, "laptop");

        assertThat(token).startsWith("pbk_").hasSize(47);
        assertThat(jdbc.sql("select token_hash from cloud.api_token where account_id = ?").param(id)
                .query(String.class).single()).hasSize(64).doesNotContain(token.substring(4));
        assertThat(tokens.verify(token)).map(Account::id).contains(id);
    }

    @Test
    void unknownAndRevokedTokensAreRefused() {
        long id = accounts.signedIn("sub-revoke", "r@b.test").id();
        String token = tokens.issue(id, "laptop");

        assertThat(tokens.verify("pbk_nope")).isEmpty();
        assertThat(tokens.verify(null)).isEmpty();

        assertThat(tokens.revoke(id, tokenId(id))).isTrue();
        assertThat(tokens.verify(token)).isEmpty();
    }

    @Test
    void anotherAccountCannotRevokeMyToken() {
        long mine = accounts.signedIn("sub-mine", "m@b.test").id();
        long other = accounts.signedIn("sub-other", "o@b.test").id();
        String token = tokens.issue(mine, "laptop");

        assertThat(tokens.revoke(other, tokenId(mine))).isFalse();
        assertThat(tokens.verify(token)).isPresent();
    }

    @Test
    void firstSignInsAtOnceMakeOneAccount() throws Exception {
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Long> ids = pool.invokeAll(IntStream.range(0, 16)
                    .<java.util.concurrent.Callable<Long>>mapToObj(
                            i -> () -> accounts.signedIn("sub-race", "race@b.test").id())
                    .toList()).stream().map(f -> {
                        try {
                            return f.get();
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        }
                    }).distinct().toList();
            assertThat(ids).hasSize(1);
        }
    }

    private static long tokenId(long account) {
        return jdbc.sql("select id from cloud.api_token where account_id = ?").param(account).query(Long.class)
                .single();
    }
}
