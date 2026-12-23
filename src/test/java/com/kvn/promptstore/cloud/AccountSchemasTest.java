package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.Editions;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class AccountSchemasTest {

    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    static DriverManagerDataSource dataSource;
    static JdbcClient jdbc;
    static AccountSchemas schemas;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbc = JdbcClient.create(dataSource);
        // public, as the app does at startup
        Flyway.configure().dataSource(dataSource).locations(Editions.cloud()).load().migrate();
        schemas = new AccountSchemas(dataSource);
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    private static long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    @Test
    void migratesEveryVersionIntoItsOwnSchema() {
        String schema = schemas.create(1);

        assertThat(schema).isEqualTo("acct_1");
        assertThat(count("select count(*) from acct_1.flyway_schema_history where success and version is not null"))
                .isEqualTo(count("select count(*) from public.flyway_schema_history where success "
                        + "and version is not null"));
        assertThat(count("select count(*) from information_schema.tables where table_schema = 'acct_1'"))
                .isEqualTo(count("select count(*) from information_schema.tables where table_schema = 'public'"));
    }

    @Test
    void rowsInOneSchemaAreInvisibleInAnother() {
        schemas.create(2);
        schemas.create(3);

        jdbc.sql("insert into acct_2.workspace(name) values ('only-mine')").update();

        assertThat(count("select count(*) from acct_2.workspace where name = 'only-mine'")).isEqualTo(1);
        assertThat(count("select count(*) from acct_3.workspace where name = 'only-mine'")).isZero();
        assertThat(count("select count(*) from public.workspace where name = 'only-mine'")).isZero();
    }

    @Test
    void createTwiceIsHarmless() {
        schemas.create(4);
        assertThat(schemas.create(4)).isEqualTo("acct_4");
    }
}
