package com.kvn.promptstore.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** {@code setup database} against a disposable PostgreSQL, the way the installer runs it. */
class DatabaseSetupTest {

    static PostgreSQLContainer pg;

    @TempDir
    Path dir;

    @BeforeAll
    static void start() {
        pg = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine")).withUsername("postgres")
                .withPassword("super secret");
        pg.start();
    }

    @AfterAll
    static void stop() {
        pg.stop();
    }

    private int setup(String appPassword) throws Exception {
        Path superFile = dir.resolve("super.txt");
        Path appFile = dir.resolve("app.txt");
        Files.writeString(superFile, "﻿super secret\r\n", StandardCharsets.UTF_8);
        Files.writeString(appFile, appPassword + "\n", StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        return SetupCli.run(new String[] {"setup", "database", "--host", pg.getHost(), "--port",
                String.valueOf(pg.getMappedPort(5432)), "--superuser", "postgres", "--superuser-password-file",
                superFile.toString(), "--user", "promptbackup", "--password-file", appFile.toString(), "--database",
                "promptbackup"}, new PrintStream(out), new PrintStream(out));
    }

    private Connection connectAsApp(String password) throws Exception {
        return DriverManager.getConnection("jdbc:postgresql://" + pg.getHost() + ":" + pg.getMappedPort(5432)
                + "/promptbackup", "promptbackup", password);
    }

    @Test
    void createsTheRoleAndADatabaseItOwnsThenOnlyUpdatesThePassword() throws Exception {
        assertThat(setup("first'pass")).isZero();
        try (Connection c = connectAsApp("first'pass"); ResultSet rs = c.createStatement().executeQuery(
                "select pg_get_userbyid(datdba), pg_encoding_to_char(encoding) from pg_database where datname = 'promptbackup'")) {
            rs.next();
            assertThat(rs.getString(1)).isEqualTo("promptbackup");
            assertThat(rs.getString(2)).isEqualTo("UTF8");
            // what migration V1 needs as the database owner (not a superuser)
            c.createStatement().execute("create extension if not exists pg_trgm");
        }

        assertThat(setup("second")).isZero();
        try (Connection c = connectAsApp("second")) {
            assertThat(c.isValid(2)).isTrue();
        }
        assertThatThrownBy(() -> connectAsApp("first'pass")).hasMessageContaining("password");
    }

    @Test
    void refusesOddNamesAndReportsConnectionProblems() throws Exception {
        assertThatThrownBy(() -> DatabaseSetup.run("127.0.0.1", 1, "postgres", "x", "bad;name", "p", "db"))
                .isInstanceOf(IllegalArgumentException.class);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = SetupCli.run(new String[] {"setup", "database", "--port", "1", "--superuser", "postgres",
                "--superuser-password-file", "missing.txt", "--user", "u", "--password-file", "missing.txt",
                "--database", "d"}, new PrintStream(new ByteArrayOutputStream()), new PrintStream(err));
        assertThat(code).isEqualTo(1);
        assertThat(err.toString()).contains("Setup database failed");
        assertThat(DatabaseSetup.literal("a'b\\c")).isEqualTo("'a''b\\c'");
    }
}
