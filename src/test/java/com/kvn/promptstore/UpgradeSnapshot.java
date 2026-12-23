package com.kvn.promptstore;

import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Every row of every table of a schema, as text, in the columns it has at one moment: taken before an update and read
 * again after it (the same columns, so what the update adds is left out), the two must be equal to the byte.
 */
public final class UpgradeSnapshot {

    private final String schema;
    private final Map<String, String> columns = new TreeMap<>();

    private UpgradeSnapshot(String schema) {
        this.schema = schema;
    }

    public static UpgradeSnapshot columnsOf(JdbcClient db, String schema) {
        UpgradeSnapshot snapshot = new UpgradeSnapshot(schema);
        db.sql("""
                select table_name, string_agg(quote_ident(column_name), ', ' order by ordinal_position) as cols
                from information_schema.columns
                where table_schema = ? and table_name <> 'flyway_schema_history'
                group by table_name""").param(schema)
                .query((rs, n) -> snapshot.columns.put(rs.getString(1), rs.getString(2))).list();
        return snapshot;
    }

    /** Table name to its rows, each as JSON text, sorted. */
    public Map<String, String> read(JdbcClient db) {
        Map<String, String> rows = new TreeMap<>();
        columns.forEach((table, cols) -> rows.put(table, db.sql("""
                select count(*) || E' rows\\n' || coalesce(string_agg(row_to_json(r)::text, E'\\n'
                       order by row_to_json(r)::text), '')
                from (select %s from %s.%s) r""".formatted(cols, schema, table)).query(String.class).single()));
        return rows;
    }
}
