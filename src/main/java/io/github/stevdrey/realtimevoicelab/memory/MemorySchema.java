package io.github.stevdrey.realtimevoicelab.memory;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;

/** Schema initialization and ownership checks for the dedicated SQLite file. */
final class MemorySchema {
    static final int APPLICATION_ID = 0x52564C4D; // RVLM
    static final int VERSION = 2;

    private MemorySchema() {}

    static void migrate(Statement sql) throws SQLException {
        int applicationId = readInteger(sql, "PRAGMA application_id");
        int version = readInteger(sql, "PRAGMA user_version");
        if (applicationId == 0 && version == 0 && isEmpty(sql)) {
            createConsentTable(sql);
            createRecordsTable(sql);
            finishSchema(sql);
            addEmbeddingColumns(sql);
        } else if (applicationId == APPLICATION_ID && version == 1) {
            requireRecordSchema(sql);
            addEmbeddingColumns(sql);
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
        requireRecordSchema(sql);
        if (readInteger(sql, """
                SELECT count(*) FROM pragma_table_info('memory_records', 'main')
                WHERE (name = 'embedding_model' AND upper(type) = 'TEXT')
                   OR (name = 'embedding_dimensions' AND upper(type) = 'INTEGER')
                   OR (name = 'embedding' AND upper(type) = 'BLOB')
                """) != 3) {
            throw new SQLException("Missing or incompatible embedding columns");
        }
    }

    private static void requireRecordSchema(Statement sql) throws SQLException {
        // Execute a schema-dependent query before inspecting the foreign key. A connection may have cached
        // the empty schema before another opener committed initialization.
        sql.executeQuery("""
                SELECT save_order, memory_records.scope, id, kind, profile_key, text, origin, source_id,
                       created_at, expires_at, grant_type, granted_at
                FROM memory_records JOIN memory_consent USING (scope) LIMIT 0
                """).close();
        requireConsentCascade(sql);
        requirePrimaryKeys(sql);
        requireScopedUniqueKeys(sql);
    }

    private static void requireConsentCascade(Statement sql) throws SQLException {
        // foreign_key_check validates rows against declared constraints, which may be missing after a restore.
        try (var keys = sql.executeQuery("PRAGMA main.foreign_key_list(memory_records)")) {
            if (!keys.next() || !"memory_consent".equals(keys.getString("table"))
                    || !"scope".equals(keys.getString("from")) || !"scope".equals(keys.getString("to"))
                    || !"CASCADE".equals(keys.getString("on_delete")) || keys.next()) {
                throw new SQLException("Missing or invalid memory consent cascade");
            }
        }
    }

    private static void requirePrimaryKeys(Statement sql) throws SQLException {
        // A rowid alias has no separate primary-key index. INTEGER PRIMARY KEY DESC and WITHOUT ROWID do.
        try (var keys = sql.executeQuery("""
                SELECT
                    (SELECT count(*) FROM pragma_table_info('memory_records', 'main') WHERE pk > 0) = 1
                    AND EXISTS (
                        SELECT 1 FROM pragma_table_info('memory_records', 'main')
                        WHERE name = 'save_order' AND upper(type) = 'INTEGER' AND pk = 1
                    )
                    AND NOT EXISTS (
                        SELECT 1 FROM pragma_index_list('memory_records', 'main') WHERE origin = 'pk'
                    ) AS save_order_key,
                    (SELECT count(*) FROM pragma_table_info('memory_consent', 'main') WHERE pk > 0) = 1
                    AND EXISTS (
                        SELECT 1 FROM pragma_table_info('memory_consent', 'main')
                        WHERE name = 'scope' AND upper(type) = 'TEXT' AND "notnull" = 1 AND pk = 1
                    ) AS consent_key
                """)) {
            if (!keys.next() || !keys.getBoolean("save_order_key") || !keys.getBoolean("consent_key")) {
                throw new SQLException("Missing or invalid memory primary key");
            }
        }
    }

    private static void requireScopedUniqueKeys(Statement sql) throws SQLException {
        var recordKeys = uniqueIndexColumns(sql, "memory_records");
        if (recordKeys.size() != 2 || !hasScopedUniqueKey(recordKeys, "id")
                || !hasScopedUniqueKey(recordKeys, "profile_key")) {
            throw new SQLException("Incompatible memory record unique keys");
        }
        var consentKeys = uniqueIndexColumns(sql, "memory_consent");
        if (consentKeys.size() != 1 || !consentKeys.contains(List.of("scope"))) {
            throw new SQLException("Incompatible memory consent unique keys");
        }
    }

    private static Collection<List<String>> uniqueIndexColumns(Statement sql, String table) throws SQLException {
        var indexColumns = new HashMap<String, List<String>>();
        // Include every unique index. A partial or expression key cannot satisfy the allowlist.
        try (var query = sql.getConnection().prepareStatement("""
                SELECT i.name AS index_name,
                       CASE WHEN i.partial = 0 AND upper(k.coll) = 'BINARY' THEN k.name END AS column_name
                FROM pragma_index_list(?, 'main') AS i
                LEFT JOIN pragma_index_xinfo(i.name, 'main') AS k ON k."key" = 1
                WHERE i."unique" = 1
                """)) {
            query.setString(1, table);
            try (var keys = query.executeQuery()) {
                while (keys.next()) {
                    indexColumns.computeIfAbsent(keys.getString("index_name"), ignored -> new ArrayList<>())
                            .add(keys.getString("column_name"));
                }
            }
        }
        return indexColumns.values();
    }

    private static boolean hasScopedUniqueKey(Collection<List<String>> indexes, String column) {
        return indexes.stream().anyMatch(key -> key.size() == 2 && key.contains("scope") && key.contains(column));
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

    private static void createConsentTable(Statement sql) throws SQLException {
        sql.executeUpdate("""
                CREATE TABLE memory_consent (
                    scope TEXT PRIMARY KEY,
                    grant_type TEXT NOT NULL CHECK (grant_type IN ('ADULT_OPT_IN', 'PARENTAL_OPT_IN')),
                    granted_at INTEGER NOT NULL
                ) STRICT
                """);
    }

    private static void createRecordsTable(Statement sql) throws SQLException {
        sql.executeUpdate("""
                CREATE TABLE memory_records (
                    save_order INTEGER PRIMARY KEY,
                    scope TEXT NOT NULL REFERENCES memory_consent(scope) ON DELETE CASCADE,
                    id TEXT NOT NULL,
                    kind TEXT NOT NULL CHECK (kind IN ('EPISODIC', 'SEMANTIC', 'PROFILE')),
                    profile_key TEXT,
                    text TEXT NOT NULL CHECK (length(text) BETWEEN 1 AND 4096),
                    origin TEXT NOT NULL CHECK (origin IN ('OPERATOR_AUTHORED', 'OPERATOR_REVIEWED')),
                    source_id TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL CHECK (expires_at > created_at),
                    UNIQUE (scope, id),
                    UNIQUE (scope, profile_key),
                    CHECK ((kind = 'PROFILE') = (profile_key IS NOT NULL))
                ) STRICT
                """);
    }

    private static void finishSchema(Statement sql) throws SQLException {
        sql.executeUpdate("""
                CREATE INDEX memory_by_scope_kind ON memory_records(scope, kind, save_order DESC)
                """);
        sql.executeUpdate("CREATE INDEX memory_by_expiry ON memory_records(expires_at)");
        sql.execute("PRAGMA application_id = " + APPLICATION_ID);
    }

    private static void addEmbeddingColumns(Statement sql) throws SQLException {
        sql.executeUpdate("ALTER TABLE memory_records ADD COLUMN embedding_model TEXT");
        sql.executeUpdate("ALTER TABLE memory_records ADD COLUMN embedding_dimensions INTEGER");
        sql.executeUpdate("""
                ALTER TABLE memory_records ADD COLUMN embedding BLOB CHECK (
                    (embedding IS NULL AND embedding_model IS NULL AND embedding_dimensions IS NULL)
                    OR (embedding IS NOT NULL AND embedding_model IS NOT NULL AND embedding_dimensions IS NOT NULL
                        AND embedding_dimensions BETWEEN 1 AND 4096 AND length(embedding) = 4 * embedding_dimensions)
                )
                """);
        sql.execute("PRAGMA user_version = " + VERSION);
    }
}
