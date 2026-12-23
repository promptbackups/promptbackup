package com.kvn.promptstore.cloud;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Sets the {@code search_path} on every borrowed connection to the bound account's schema, so a pooled connection never
 * keeps the previous one. With no account bound only the {@code cloud} control schema is searched: no chat tables.
 */
public class TenantDataSource extends DelegatingDataSource {

    public TenantDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return scoped(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return scoped(super.getConnection(username, password));
    }

    private static Connection scoped(Connection connection) throws SQLException {
        // Tenant only lets acct_<digits> through, so the name is safe to put in the statement
        String path = Tenant.current().map(schema -> schema + ", public").orElse("cloud");
        try (Statement statement = connection.createStatement()) {
            statement.execute("set search_path to " + path);
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }
}
