package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.io.InterruptedIOException;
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
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.PriorityQueue;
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
public final class SqliteMemoryStore implements MemoryStore, VectorStore, MemoryRetrieval {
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
        return insert(scope, content, provenance, ttl, null);
    }

    /** An indexed creation must never silently replace an existing profile key. */
    MemoryRecord addIndexed(MemoryScope scope, Content content, Provenance provenance, Duration ttl, Embedding vector)
            throws IOException {
        return insert(scope, content, provenance, ttl, requireNonNull(vector));
    }

    private MemoryRecord insert(MemoryScope scope, Content content, Provenance provenance, Duration ttl,
                                Embedding vector) throws IOException {
        long ttlMillis;
        try {
            ttlMillis = requireNonNull(ttl).toMillis();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Memory TTL is out of range");
        }
        if (ttlMillis < 1) {
            throw new IllegalArgumentException("Memory TTL must be at least one millisecond");
        }
        VectorOperation<MemoryRecord> save = (connection, key, created) -> {
            long expiry;
            try {
                expiry = Math.addExact(created, ttlMillis);
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException("Memory TTL is out of range");
            }
            var record = new MemoryRecord(UUID.randomUUID(), content, provenance,
                    Instant.ofEpochMilli(created), Instant.ofEpochMilli(expiry));
            String profileKey = content instanceof Profile profile ? profile.key() : null;
            if (profileKey != null && vector == null) {
                // A profile key holds one value per scope. Without a grant the scope has no rows to replace.
                update(connection, "DELETE FROM memory_records WHERE scope = ? AND profile_key = ?",
                        key, profileKey);
            } else if (profileKey != null) {
                // BEGIN IMMEDIATE keeps the key stable between this check and the create-only insert.
                requireUnusedKey(connection, scope, profileKey, created);
            }
            // A single write checks the grant and inserts. A concurrent revoke either wins first or cascades.
            int inserted = update(connection, """
                    INSERT OR ABORT INTO memory_records
                        (scope, id, kind, profile_key, text, origin, source_id, created_at, expires_at)
                    SELECT scope, ?, ?, ?, ?, ?, ?, ?, ?
                    FROM memory_consent WHERE scope = ? AND grant_type = ?
                    """, record.id().toString(), content.kind().name(), profileKey, content.text(),
                    provenance.origin().name(), provenance.sourceId().toString(), created, expiry,
                    key, Consent.requiredFor(scope).name());
            if (inserted == 0) {
                throw new IllegalStateException("Memory consent is required for this scope");
            }
            if (vector != null) {
                attachRequired(connection, scope, content.kind(), record.id(), vector, created);
            }
            return record;
        };
        return vector == null
                ? inTransaction(Transaction.WRITE, connection -> save.run(connection, scope.storageKey(), clock.millis()))
                : withVectorSnapshot(scope, save);
    }

    private void requireUnusedKey(Connection connection, MemoryScope scope, String profileKey, long now)
            throws SQLException, DuplicateProfileKeyException {
        try (var query = connection.prepareStatement("""
                SELECT id FROM memory_records JOIN memory_consent USING (scope)
                WHERE scope = ? AND grant_type = ? AND kind = 'PROFILE' AND profile_key = ? AND expires_at > ?
                """)) {
            query.setString(1, scope.storageKey());
            query.setString(2, Consent.requiredFor(scope).name());
            query.setString(3, profileKey);
            query.setLong(4, now);
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    throw new DuplicateProfileKeyException(readId(rows.getString(1)));
                }
            }
        }
    }

    @Override
    public List<MemoryRecord> list(MemoryScope scope, Kind kind, int limit) throws IOException {
        return list(scope, kind, limit, 0);
    }

    List<MemoryRecord> list(MemoryScope scope, Kind kind, int limit, int offset) throws IOException {
        if (limit < 1 || limit > MAX_LIST_SIZE || offset < 0) {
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
                    ORDER BY save_order DESC LIMIT ? OFFSET ?
                    """)) {
                query.setString(1, scopeKey);
                query.setString(2, Consent.requiredFor(scope).name());
                query.setString(3, kind.name());
                query.setLong(4, now);
                query.setInt(5, limit);
                query.setInt(6, offset);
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
    public boolean put(MemoryScope scope, Kind kind, UUID id, Embedding vector) throws IOException {
        return withVectorSnapshot(scope, (connection, key, now) -> attach(connection, scope, kind, id, vector, now));
    }

    private void attachRequired(Connection connection, MemoryScope scope, Kind kind, UUID id, Embedding vector, long now)
            throws SQLException, IOException {
        if (!attach(connection, scope, kind, id, vector, now)) {
            throw new SQLException("Memory indexing failed");
        }
    }

    private boolean attach(Connection connection, MemoryScope scope, Kind kind, UUID id, Embedding vector, long now)
            throws SQLException, IOException {
        String key = scope.storageKey();
        try (var check = connection.prepareStatement("""
                SELECT EXISTS (
                    SELECT 1 FROM memory_records AS indexed_record
                    WHERE indexed_record.scope = target.scope AND indexed_record.kind = target.kind
                        AND indexed_record.id <> target.id
                        AND indexed_record.embedding IS NOT NULL
                        AND (indexed_record.embedding_model IS NOT ? OR indexed_record.embedding_dimensions IS NOT ?)
                ) AS incompatible
                FROM memory_records AS target JOIN memory_consent USING (scope)
                WHERE target.scope = ? AND grant_type = ? AND target.kind = ? AND target.id = ?
                    AND target.expires_at > ?
                """)) {
            check.setString(1, vector.space().model());
            check.setInt(2, vector.space().dimensions());
            check.setString(3, key);
            check.setString(4, Consent.requiredFor(scope).name());
            check.setString(5, kind.name());
            check.setString(6, id.toString());
            check.setLong(7, now);
            try (var rows = check.executeQuery()) {
                if (!rows.next()) {
                    return false;
                }
                if (rows.getBoolean("incompatible")) {
                    throw new IllegalArgumentException("Incompatible embedding spaces");
                }
            }
        }
        boolean attached = update(connection, """
                UPDATE memory_records SET embedding_model = ?, embedding_dimensions = ?, embedding = ?
                WHERE scope = ? AND kind = ? AND id = ? AND expires_at > ?
                AND EXISTS (SELECT 1 FROM memory_consent WHERE scope = ? AND grant_type = ?)
                """, vector.space().model(), vector.space().dimensions(), vector.encode(), key, kind.name(),
                id.toString(), now, key, Consent.requiredFor(scope).name()) == 1;
        requireNotInterrupted();
        return attached;
    }

    @Override
    public List<Match> search(MemoryScope scope, Kind kind, Embedding query, int k) throws IOException {
        if (k < 1 || k > MAX_LIST_SIZE) {
            throw new IllegalArgumentException("Invalid vector search limit");
        }
        requireNonNull(query);
        return withVectorSnapshot(scope, (connection, key, now) -> rank(connection, scope, kind, query, k, now));
    }

    private List<Match> rank(Connection connection, MemoryScope scope, Kind kind, Embedding query, int k, long now)
            throws SQLException, IOException {
        String key = scope.storageKey();
        var order = Comparator.comparingDouble(Match::cosine).reversed().thenComparing(m -> m.id().toString());
        var best = new PriorityQueue<Match>(k, order.reversed());
        try (var statement = connection.prepareStatement("""
                SELECT id, embedding_model, embedding_dimensions, embedding,
                       typeof(embedding_model) = 'text' AND typeof(embedding_dimensions) = 'integer'
                           AND typeof(embedding) = 'blob' AS valid_storage
                FROM memory_records JOIN memory_consent USING (scope)
                WHERE scope = ? AND grant_type = ? AND kind = ? AND expires_at > ?
                    AND (embedding IS NOT NULL OR embedding_model IS NOT NULL OR embedding_dimensions IS NOT NULL)
                """)) {
            statement.setString(1, key);
            statement.setString(2, Consent.requiredFor(scope).name());
            statement.setString(3, kind.name());
            statement.setLong(4, now);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    requireNotInterrupted();
                    // JDBC getters can convert a restored TEXT value into plausible Float32 bytes.
                    if (!rows.getBoolean("valid_storage")) {
                        throw new SQLException("Invalid embedding storage");
                    }
                    if (!query.space().model().equals(rows.getString(2))
                            || query.space().dimensions() != rows.getLong(3)) {
                        throw new IllegalArgumentException("Incompatible embedding spaces");
                    }
                    best.add(readMatch(rows, query));
                    if (best.size() > k) {
                        best.remove();
                    }
                }
            }
        }
        requireNotInterrupted();
        return best.stream().sorted(order).toList();
    }

    @Override
    public Results retrieve(MemoryScope scope, Kind kind, Embedding query, Limits limits) throws IOException {
        requireNonNull(query);
        return withVectorSnapshot(scope, (connection, key, now) -> {
            // Resolve only ranked IDs, under the same lock and grant as the vector scan.
            var hits = new ArrayList<Hit>();
            int remaining = limits.textBytes();
            int omitted = 0;
            for (var match : rank(connection, scope, kind, query, limits.topK(), now)) {
                requireNotInterrupted();
                if (match.cosine() < limits.minimumCosine()) {
                    break;
                }
                var record = find(connection, scope, kind, match.id(), now).orElseThrow();
                var hit = new Hit(record, match.cosine());
                int size = hit.textBytes();
                if (size <= remaining) {
                    hits.add(hit);
                    remaining -= size;
                } else {
                    omitted++;
                }
            }
            requireNotInterrupted();
            return new Results(hits, omitted);
        });
    }

    private Optional<MemoryRecord> find(Connection connection, MemoryScope scope, Kind kind, UUID id, long now)
            throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT id, kind, profile_key, text, origin, source_id, created_at, expires_at
                FROM memory_records JOIN memory_consent USING (scope)
                WHERE scope = ? AND grant_type = ? AND kind = ? AND id = ? AND expires_at > ?
                """)) {
            query.setString(1, scope.storageKey());
            query.setString(2, Consent.requiredFor(scope).name());
            query.setString(3, kind.name());
            query.setString(4, id.toString());
            query.setLong(5, now);
            try (var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(readRecord(rows)) : Optional.empty();
            }
        }
    }

    /** Rotate the ID so stale edits and late vector writes cannot target the revised text. */
    boolean editIndexed(MemoryScope scope, Kind kind, UUID id, String text, Embedding vector) throws IOException {
        MemoryRecord.validateText(text);
        return withVectorSnapshot(scope, (connection, key, now) -> {
            var current = find(connection, scope, kind, id, now);
            if (current.isEmpty()) {
                return false;
            }
            if (current.get().content().text().equals(text)) {
                return true;
            }
            var revised = UUID.randomUUID();
            update(connection, """
                    UPDATE memory_records SET id = ?, text = ?, origin = ?
                    WHERE scope = ? AND kind = ? AND id = ?
                    """, revised.toString(), text, Origin.OPERATOR_AUTHORED.name(), key, kind.name(), id.toString());
            attachRequired(connection, scope, kind, revised, vector, now);
            return true;
        });
    }

    private <T> T withVectorSnapshot(MemoryScope scope, VectorOperation<T> operation) throws IOException {
        purgeExpired(scope);
        return inTransaction(Transaction.WRITE, connection -> {
            String key = scope.storageKey();
            long now = clock.millis();
            update(connection, "DELETE FROM memory_records WHERE scope = ? AND expires_at <= ?", key, now);
            // More rows may have expired while acquiring the write lock. Keep that purge on failure.
            try (var sql = connection.createStatement()) {
                sql.execute("SAVEPOINT vector_work");
                try {
                    return operation.run(connection, key, now);
                } catch (SQLException | IOException | RuntimeException failure) {
                    sql.execute("ROLLBACK TO vector_work");
                    sql.execute("COMMIT");
                    throw failure;
                }
            }
        });
    }

    /** Commits observed expirations separately, so a later failure or cancellation cannot restore them. */
    private void purgeExpired(MemoryScope scope) throws IOException {
        inTransaction(Transaction.WRITE, connection -> update(connection,
                "DELETE FROM memory_records WHERE scope = ? AND expires_at <= ?", scope.storageKey(), clock.millis()));
    }

    private void requireNotInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Memory operation cancelled");
        }
    }

    private Match readMatch(ResultSet rows, Embedding query) throws SQLException {
        try {
            var vector = Embedding.decode(query.space(), rows.getBytes(4));
            return new Match(readId(rows.getString(1)), query.cosine(vector));
        } catch (RuntimeException invalid) {
            throw new SQLException("Invalid stored embedding");
        }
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
    private interface VectorOperation<T> {
        T run(Connection connection, String key, long now) throws SQLException, IOException;
    }

    @FunctionalInterface
    private interface SqlOperation<T> {
        T run(Connection connection) throws SQLException, IOException;
    }
}
