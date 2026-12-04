package com.kvn.promptstore.setup;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Creates the app's login role and database in the bundled PostgreSQL, connected as its superuser; idempotent (the
 * role's password is set on every run, so the installer's .env and the database always agree). The role owns the
 * database, which is enough for the migrations (pg_trgm is a trusted extension).
 */
final class DatabaseSetup {

    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]{0,62}");

    private DatabaseSetup() {
    }

    /** What happened, one line per step. */
    static List<String> run(String host, int port, String superuser, String superuserPassword, String user,
            String password, String database) throws SQLException {
        for (String name : List.of(superuser, user, database)) {
            if (!IDENTIFIER.matcher(name).matches()) {
                throw new IllegalArgumentException("Not a simple lower-case name: " + name);
            }
        }
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("The app user's password is empty");
        }
        Properties props = new Properties();
        props.setProperty("user", superuser);
        props.setProperty("password", superuserPassword);
        props.setProperty("connectTimeout", "10");
        List<String> done = new ArrayList<>();
        String url = "jdbc:postgresql://" + host + ":" + port + "/postgres";
        try (Connection c = DriverManager.getConnection(url, props); Statement st = c.createStatement()) {
            boolean roleExists = exists(c, "select 1 from pg_roles where rolname = ?", user);
            st.execute((roleExists ? "ALTER ROLE " : "CREATE ROLE ") + user + " LOGIN PASSWORD " + literal(password));
            done.add(roleExists ? "role " + user + ": password set" : "role " + user + " created");
            if (exists(c, "select 1 from pg_database where datname = ?", database)) {
                done.add("database " + database + " already exists");
            } else {
                st.execute("CREATE DATABASE " + database + " OWNER " + user + " ENCODING 'UTF8' TEMPLATE template0");
                done.add("database " + database + " created (owner " + user + ")");
            }
        }
        return done;
    }

    private static boolean exists(Connection c, String sql, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** A SQL string literal (passwords cannot be bind parameters in CREATE/ALTER ROLE). */
    static String literal(String value) {
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("NUL in password");
        }
        return "'" + value.replace("'", "''") + "'";
    }
}
