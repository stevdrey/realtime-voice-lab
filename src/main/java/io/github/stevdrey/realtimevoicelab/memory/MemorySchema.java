package io.github.stevdrey.realtimevoicelab.memory;

import java.sql.SQLException;
import java.sql.Statement;

/** Schema ownership checks and forward migrations for the dedicated SQLite file. */
final class MemorySchema {
    static final int APPLICATION_ID = 0x52564C4D; // RVLM
    static final int VERSION = 1;

    private MemorySchema() {}

    static void migrate(Statement sql) throws SQLException {
        if (readInteger(sql, "PRAGMA application_id") == 0
                && readInteger(sql, "PRAGMA user_version") == 0 && isEmpty(sql)) {
            createVersionOne(sql);
        }
        requireCompatible(sql);
        try (var check = sql.executeQuery("PRAGMA quick_check(1)")) {
            if (!check.next() || !"ok".equals(check.getString(1))) {
                throw new SQLException("Invalid memory database");
            }
        }
        try (var check = sql.executeQuery("PRAGMA foreign_key_check")) {
            if (check.next()) {
                throw new SQLException("Invalid memory references");
            }
        }
    }

    static void requireCompatible(Statement sql) throws SQLException {
        if (readInteger(sql, "PRAGMA application_id") != APPLICATION_ID
                || readInteger(sql, "PRAGMA user_version") != VERSION) {
            throw new SQLException("Unsupported memory database");
        }
        // Execute a schema-dependent query before inspecting the foreign key. A connection may have cached
        // the empty schema before another opener committed the migration.
        sql.executeQuery("""
                SELECT memory_records.scope, id, kind, profile_key, text, origin, source_id, created_at, expires_at,
                       grant_type, granted_at
                FROM memory_records JOIN memory_consent USING (scope) LIMIT 0
                """).close();
        // foreign_key_check validates rows against declared constraints, which may be missing after a restore.
        try (var keys = sql.executeQuery("PRAGMA main.foreign_key_list(memory_records)")) {
            if (!keys.next() || !"memory_consent".equals(keys.getString("table"))
                    || !"scope".equals(keys.getString("from")) || !"scope".equals(keys.getString("to"))
                    || !"CASCADE".equals(keys.getString("on_delete")) || keys.next()) {
                throw new SQLException("Missing or invalid memory consent cascade");
            }
        }
    }

    private static boolean isEmpty(Statement sql) throws SQLException {
        try (var rows = sql.executeQuery("SELECT 1 FROM sqlite_schema LIMIT 1")) {
            return !rows.next();
        }
    }

    private static int readInteger(Statement sql, String query) throws SQLException {
        try (var rows = sql.executeQuery(query)) {
            if (!rows.next()) {
                throw new SQLException("Missing memory metadata");
            }
            return rows.getInt(1);
        }
    }

    private static void createVersionOne(Statement sql) throws SQLException {
        sql.executeUpdate("""
                CREATE TABLE memory_consent (
                    scope TEXT PRIMARY KEY,
                    grant_type TEXT NOT NULL CHECK (grant_type IN ('ADULT_OPT_IN', 'PARENTAL_OPT_IN')),
                    granted_at INTEGER NOT NULL
                ) STRICT
                """);
        sql.executeUpdate("""
                CREATE TABLE memory_records (
                    scope TEXT NOT NULL REFERENCES memory_consent(scope) ON DELETE CASCADE,
                    id TEXT NOT NULL,
                    kind TEXT NOT NULL CHECK (kind IN ('EPISODIC', 'SEMANTIC', 'PROFILE')),
                    profile_key TEXT,
                    text TEXT NOT NULL CHECK (length(text) BETWEEN 1 AND 4096),
                    origin TEXT NOT NULL CHECK (origin IN ('OPERATOR_AUTHORED', 'OPERATOR_REVIEWED')),
                    source_id TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL CHECK (expires_at > created_at),
                    PRIMARY KEY (scope, id),
                    CHECK ((kind = 'PROFILE') = (profile_key IS NOT NULL))
                ) STRICT
                """);
        sql.executeUpdate("""
                CREATE INDEX memory_by_scope_kind ON memory_records(scope, kind, created_at DESC, id)
                """);
        sql.executeUpdate("CREATE INDEX memory_by_expiry ON memory_records(expires_at)");
        sql.execute("PRAGMA application_id = " + APPLICATION_ID);
        sql.execute("PRAGMA user_version = " + VERSION);
    }
}
