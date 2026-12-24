package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.Editions;
import com.kvn.promptstore.UpgradeSnapshot;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The live cloud database (public and each account's schema, migrated up to V45 sync and V46 sign-in) takes the next
 * version with every row unchanged: the prompt library's and the import's columns are added, and nothing that ran is
 * changed.
 */
class CloudUpgradeTest {

    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    private static final String EXACT = "  keep\r\n\tme: naïve 🚀  \r\n";
    /** What the live cloud ran: the shared migrations up to 44, then its own two, byte for byte as released. */
    private static final String[] LIVE = {"classpath:db/migration", "classpath:released/cloud-88f557d"};

    static DataSource plain;
    static DataSource tenant;
    static JdbcClient jdbc;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        plain = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        tenant = new TenantDataSource(plain);
        jdbc = JdbcClient.create(plain);
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    private static Flyway flyway(DataSource ds, String schema, String[] locations, String target) {
        var config = Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).locations(locations);
        return (target == null ? config : config.target(target)).load();
    }

    private static List<String> versionsFrom45(String schema) {
        return jdbc.sql("select version from " + schema + ".flyway_schema_history where version::int >= 45 "
                + "order by version::int").query(String.class).list();
    }

    private static void fill(String schema, UUID syncId) {
        Tenant.run(schema, () -> {
            JdbcClient db = JdbcClient.create(tenant);
            long ws = db.sql("insert into workspace(name) values ('garden') returning id").query(Long.class).single();
            long nb = db.sql("insert into notebook(workspace_id, name) values (?, 'Beds') returning id").param(ws)
                    .query(Long.class).single();
            db.sql("""
                    insert into prompt_entry(workspace_id, prompt, response, tags, content_hash, sync_id)
                    values (?, ?, ?, '{soil}', 'h1', ?)""").params(ws, EXACT, EXACT, syncId).update();
            db.sql("insert into note(workspace_id, notebook_id, title, content) values (?, ?, 'T', ?)")
                    .params(ws, nb, EXACT).update();
            db.sql("insert into prompt_template(name, command, body) values ('Plan', 'plan', ?)").param(EXACT)
                    .update();
        });
    }

    @Test
    void theLiveCloudSchemasKeepEveryRowByteForByte() {
        flyway(plain, "public", LIVE, "46").migrate();
        List<String> accounts = List.of("acct_1", "acct_2");
        for (String schema : accounts) {
            Tenant.run(schema, () -> flyway(tenant, schema, LIVE, "46").migrate());
        }
        UUID syncId = UUID.randomUUID();
        fill("acct_1", syncId);
        fill("acct_2", UUID.randomUUID());
        var columns = accounts.stream().map(schema -> UpgradeSnapshot.columnsOf(jdbc, schema)).toList();
        var before = columns.stream().map(c -> c.read(jdbc)).toList();
        assertThat(before.getFirst().get("prompt_entry")).startsWith("1 rows");

        Flyway publicSchema = flyway(plain, "public", Editions.cloud(), null); // as the app does at startup
        publicSchema.migrate();
        publicSchema.validate();
        AccountSchemas upgraded = new AccountSchemas(tenant); // and for an account at its first request
        upgraded.create(1);
        upgraded.create(2);
        for (String schema : accounts) {
            Tenant.run(schema, () -> flyway(tenant, schema, Editions.cloud(), null).validate());
        }

        for (int i = 0; i < accounts.size(); i++) {
            assertThat(columns.get(i).read(jdbc)).as(accounts.get(i)).isEqualTo(before.get(i));
        }
        assertThat(versionsFrom45("public"))
                .containsExactly("45", "46", "47", "48", "49", "50", "51", "52", "53", "54");
        assertThat(versionsFrom45("acct_1"))
                .containsExactly("45", "46", "47", "48", "49", "50", "51", "52", "53", "54");
        assertThat(jdbc.sql("select sync_id from acct_1.prompt_entry").query(UUID.class).single()).isEqualTo(syncId);
        assertThat(jdbc.sql("""
                select count(*) from acct_1.prompt_template where description = '' and tags = '{}' and use_count = 0
                  and starred_at is null and last_used_at is null""").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select body from acct_1.prompt_template").query(String.class).single()).isEqualTo(EXACT);
    }
}
