package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kvn.promptstore.Editions;
import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class TenantDataSourceTest {

    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    static HikariDataSource pool;
    static JdbcClient jdbc;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        pool = new HikariDataSource();
        pool.setJdbcUrl(POSTGRES.getJdbcUrl());
        pool.setUsername(POSTGRES.getUsername());
        pool.setPassword(POSTGRES.getPassword());
        pool.setMaximumPoolSize(1); // every borrow reuses the same connection
        var plain = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(plain).locations(Editions.cloud()).load().migrate();
        AccountSchemas schemas = new AccountSchemas(plain);
        schemas.create(1);
        schemas.create(2);
        jdbc = JdbcClient.create(new TenantDataSource(pool));
    }

    @AfterAll
    static void stop() {
        pool.close();
        POSTGRES.stop();
    }

    private static List<String> workspaces() {
        return jdbc.sql("select name from workspace where name like 'mine-%'").query(String.class).list();
    }

    private static void add(String name) {
        jdbc.sql("insert into workspace(name) values (?)").param(name).update();
    }

    @Test
    void aReusedConnectionNeverCarriesAnotherAccountsSchema() {
        Tenant.run("acct_1", () -> add("mine-one"));
        Tenant.run("acct_2", () -> add("mine-two"));

        assertThat(Tenant.call("acct_1", TenantDataSourceTest::workspaces)).containsExactly("mine-one");
        assertThat(Tenant.call("acct_2", TenantDataSourceTest::workspaces)).containsExactly("mine-two");
        assertThat(Tenant.current()).isEmpty();
        // with no account bound there are no chat tables at all, not even the desktop's in public
        assertThatThrownBy(TenantDataSourceTest::workspaces).hasMessageContaining("workspace");
    }

    @Test
    void onlyAnAccountSchemaNameCanBeBound() {
        assertThatThrownBy(() -> Tenant.run("acct_1\", public; drop schema acct_2", () -> { }))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
