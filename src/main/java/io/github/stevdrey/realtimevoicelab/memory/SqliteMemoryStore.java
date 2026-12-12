package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Content;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Episode;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Origin;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Profile;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Provenance;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Semantic;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.util.Objects.requireNonNull;

/** Local SQLite storage. Each operation owns and closes its JDBC connection. */
public final class SqliteMemoryStore implements MemoryStore {
    private static final String PURGE_EXPIRED = "DELETE FROM memory_records WHERE expires_at <= ?";
    private static final String UNAVAILABLE = "Local memory database is unavailable or invalid";
    private static final Set<PosixFilePermission> OWNER_ONLY = Set.copyOf(PosixFilePermissions.fromString("rw-------"));

    private final Path path;
    private final boolean posix;
    private final String url;
    private final Clock clock;

    /** The caller supplies a database file inside an existing, trusted local directory. */
    public SqliteMemoryStore(Path file, Clock clock) throws IOException {
        this.clock = requireNonNull(clock);
        path = file.toAbsolutePath().normalize();
        posix = path.getFileSystem().supportedFileAttributeViews().contains("posix");
        createFileIfMissing();
        // The file already exists. mode=rw prevents later calls from recreating a removed database.
        url = "jdbc:sqlite:" + path.toUri().toASCIIString() + "?mode=rw";
        inTransaction(Transaction.INITIALIZE, connection -> update(connection, PURGE_EXPIRED, clock.millis()));
    }

    @Override
    public void grantConsent(MemoryScope scope, Consent consent) throws IOException {
        if (consent != Consent.requiredFor(scope)) {
            throw new IllegalArgumentException("Invalid consent for memory scope");
        }
        inTransaction(Transaction.WRITE, connection -> update(connection, """
                INSERT OR ABORT INTO memory_consent(scope, grant_type, granted_at) VALUES (?, ?, ?)
                ON CONFLICT(scope) DO NOTHING
                """, scope.storageKey(), consent.name(), clock.millis()));
    }

    @Override
    public boolean hasConsent(MemoryScope scope) throws IOException {
        return inTransaction(Transaction.READ, connection -> {
            try (var query = connection.prepareStatement("""
                    SELECT 1 FROM memory_consent WHERE scope = ? AND grant_type = ?
                    """)) {
                query.setString(1, scope.storageKey());
                query.setString(2, Consent.requiredFor(scope).name());
                try (var rows = query.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    @Override
    public void revokeConsent(MemoryScope scope) throws IOException {
        inTransaction(Transaction.WRITE, connection -> update(connection, "DELETE FROM memory_consent WHERE scope = ?",
                scope.storageKey()));
    }

    @Override
    public MemoryRecord save(MemoryScope scope, Content content, Provenance provenance, Duration ttl) throws IOException {
        long ttlMillis;
        try {
            ttlMillis = requireNonNull(ttl).toMillis();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Memory TTL is out of range");
        }
        if (ttlMillis < 1) {
            throw new IllegalArgumentException("Memory TTL must be at least one millisecond");
        }
        return inTransaction(Transaction.WRITE, connection -> {
            long created = clock.millis();
            long expiry;
            try {
                expiry = Math.addExact(created, ttlMillis);
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException("Memory TTL is out of range");
            }
            var record = new MemoryRecord(UUID.randomUUID(), content, provenance,
                    Instant.ofEpochMilli(created), Instant.ofEpochMilli(expiry));
            String profileKey = content instanceof Profile profile ? profile.key() : null;
            if (profileKey != null) {
                // A profile key holds one value per scope. Without a grant the scope has no rows to replace.
                update(connection, "DELETE FROM memory_records WHERE scope = ? AND profile_key = ?",
                        scope.storageKey(), profileKey);
            }
            // A single write checks the grant and inserts. A concurrent revoke either wins first or cascades.
            int inserted = update(connection, """
                    INSERT OR ABORT INTO memory_records
                        (scope, id, kind, profile_key, text, origin, source_id, created_at, expires_at)
                    SELECT scope, ?, ?, ?, ?, ?, ?, ?, ?
                    FROM memory_consent WHERE scope = ? AND grant_type = ?
                    """, record.id().toString(), content.kind().name(), profileKey, content.text(),
                    provenance.origin().name(), provenance.sourceId().toString(), created, expiry,
                    scope.storageKey(), Consent.requiredFor(scope).name());
            if (inserted == 0) {
                throw new IllegalStateException("Memory consent is required for this scope");
            }
            return record;
        });
    }

    @Override
    public List<MemoryRecord> list(MemoryScope scope, Kind kind, int limit) throws IOException {
        if (limit < 1 || limit > MAX_LIST_SIZE) {
            throw new IllegalArgumentException("Invalid memory list limit");
        }
        return inTransaction(Transaction.WRITE, connection -> {
            String scopeKey = scope.storageKey();
            long now = clock.millis();
            // Commit observed expirations with the lookup so a wall-clock rollback cannot reveal them again.
            update(connection, "DELETE FROM memory_records WHERE scope = ? AND expires_at <= ?", scopeKey, now);
            try (var query = connection.prepareStatement("""
                    SELECT id, kind, profile_key, text, origin, source_id, created_at, expires_at
                    FROM memory_records JOIN memory_consent USING (scope)
                    WHERE scope = ? AND grant_type = ? AND kind = ? AND expires_at > ?
                    ORDER BY save_order DESC LIMIT ?
                    """)) {
                query.setString(1, scopeKey);
                query.setString(2, Consent.requiredFor(scope).name());
                query.setString(3, kind.name());
                query.setLong(4, now);
                query.setInt(5, limit);
                var records = new ArrayList<MemoryRecord>();
                try (var rows = query.executeQuery()) {
                    while (rows.next()) {
                        records.add(readRecord(rows));
                    }
                }
                return List.copyOf(records);
            }
        });
    }

    @Override
    public boolean delete(MemoryScope scope, UUID id) throws IOException {
        return inTransaction(Transaction.WRITE, connection -> update(connection, """
                DELETE FROM memory_records WHERE scope = ? AND id = ?
                """, scope.storageKey(), id.toString())) == 1;
    }

    @Override
    public int purgeExpired() throws IOException {
        return inTransaction(Transaction.WRITE, connection -> update(connection, PURGE_EXPIRED, clock.millis()));
    }

    private MemoryRecord readRecord(ResultSet rows) throws SQLException {
        try {
            String text = rows.getString("text");
            Content content = switch (Kind.valueOf(rows.getString("kind"))) {
                case EPISODIC -> new Episode(text);
                case SEMANTIC -> new Semantic(text);
                case PROFILE -> new Profile(rows.getString("profile_key"), text);
            };
            var provenance = new Provenance(Origin.valueOf(rows.getString("origin")),
                    readId(rows.getString("source_id")));
            return new MemoryRecord(readId(rows.getString("id")), content, provenance,
                    Instant.ofEpochMilli(rows.getLong("created_at")), Instant.ofEpochMilli(rows.getLong("expires_at")));
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new SQLException("Invalid memory record");
        }
    }

    private UUID readId(String value) {
        var id = UUID.fromString(value);
        if (!id.toString().equals(value)) {
            throw new IllegalArgumentException("Invalid memory ID");
        }
        return id;
    }

    private int update(Connection connection, String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                statement.setObject(index + 1, values[index]);
            }
            return statement.executeUpdate();
        }
    }

    private void createFileIfMissing() throws IOException {
        try {
            if (posix) {
                Files.createFile(path, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
            } else {
                Files.createFile(path);
            }
        } catch (FileAlreadyExistsException existing) {
            // Validate the file before opening each JDBC connection.
        } catch (IOException invalid) {
            throw new IOException(UNAVAILABLE);
        }
    }

    private void requirePrivateFile() throws IOException {
        if (!posix) {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                throw new IOException(UNAVAILABLE);
            }
            return;
        }

        PosixFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, PosixFileAttributes.class, NOFOLLOW_LINKS);
        } catch (IOException invalid) {
            throw new IOException(UNAVAILABLE);
        }
        if (!attributes.isRegularFile()) {
            throw new IOException(UNAVAILABLE);
        }
        if (!OWNER_ONLY.containsAll(attributes.permissions())) {
            throw new IOException("Local memory database requires owner-only read/write permissions");
        }
    }

    private <T> T inTransaction(Transaction transaction, SqlOperation<T> operation) throws IOException {
        requirePrivateFile();
        try (var connection = DriverManager.getConnection(url);
                var sql = connection.createStatement()) {
            sql.execute("PRAGMA busy_timeout = 2500");
            sql.execute("PRAGMA trusted_schema = OFF");
            sql.execute("PRAGMA foreign_keys = ON");
            sql.execute("PRAGMA secure_delete = ON");
            sql.execute("PRAGMA temp_store = MEMORY");
            try (var mode = sql.executeQuery("PRAGMA journal_mode")) {
                if (!mode.next() || !"delete".equalsIgnoreCase(mode.getString(1))) {
                    throw new SQLException("Unsupported memory journal mode");
                }
            }
            // Keep the schema check and the operation in one snapshot. Reserve the write before checking metadata.
            sql.execute(transaction == Transaction.READ ? "BEGIN" : "BEGIN IMMEDIATE");
            if (transaction == Transaction.INITIALIZE) {
                MemorySchema.migrate(sql);
            } else {
                MemorySchema.requireCompatible(sql);
            }
            T result = operation.run(connection);
            sql.execute("COMMIT");
            return result;
        } catch (SQLException failure) {
            // JDBC messages can include file names or database contents.
            throw new IOException(UNAVAILABLE + " (SQLite code " + failure.getErrorCode() + ")");
        }
    }

    private enum Transaction { INITIALIZE, READ, WRITE }

    @FunctionalInterface
    private interface SqlOperation<T> {
        T run(Connection connection) throws SQLException;
    }
}
