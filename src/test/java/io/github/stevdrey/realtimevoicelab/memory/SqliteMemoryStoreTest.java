package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Episode;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Origin;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Profile;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Provenance;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Semantic;
import io.github.stevdrey.realtimevoicelab.memory.MemoryScope.Audience;
import io.github.stevdrey.realtimevoicelab.memory.MemoryStore.Consent;
import io.github.stevdrey.realtimevoicelab.realtime.RoleDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class SqliteMemoryStoreTest {
    private static final Duration TTL = Duration.ofMinutes(10);
    private static final Provenance SOURCE = new Provenance(Origin.OPERATOR_REVIEWED, UUID.randomUUID());
    private static final String MARKER = "FICTIONAL_MOON_GARDEN_MARKER";

    @TempDir Path directory;
    private final TestClock clock = new TestClock();
    private final MemoryScope scope = new MemoryScope(UUID.randomUUID(), RoleDefinition.ENGLISH_COACH,
            Optional.of(UUID.randomUUID()), Audience.ADULT);

    @Test
    void migratesAnEmptyFileAndReopensAllDurableKindsWithProvenance() throws Exception {
        var file = directory.resolve("local memory #1.sqlite");
        createPrivateFixture(file);
        var store = open(file);
        assertEquals(MemorySchema.APPLICATION_ID, integer(file, "PRAGMA application_id"));
        assertEquals(MemorySchema.VERSION, integer(file, "PRAGMA user_version"));
        assertFalse(store.hasConsent(scope));
        assertThrows(IllegalStateException.class, () -> store.save(scope, new Episode(MARKER), SOURCE, TTL));
        assertFalse(hasMarker(file));

        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var episode = store.save(scope, new Episode("The lantern lit up 🌙"), SOURCE, TTL);
        var fact = store.save(scope, new Semantic("The moon garden has two paths"), SOURCE, TTL);
        var preference = store.save(scope, new Profile("story.palette", "índigo"), SOURCE, TTL);
        assertEquals(SOURCE, preference.provenance());
        assertEquals(clock.instant(), preference.createdAt());
        assertEquals(clock.instant().plus(TTL), preference.expiresAt());

        var reopened = open(file);
        assertTrue(reopened.hasConsent(scope));
        assertEquals(List.of(episode), reopened.list(scope, Kind.EPISODIC, 10));
        assertEquals(List.of(fact), reopened.list(scope, Kind.SEMANTIC, 10));
        assertEquals(List.of(preference), reopened.list(scope, Kind.PROFILE, 10));
    }

    @Test
    void filtersByEveryScopeDimensionBeforeLimitingAndDeleting() throws Exception {
        var store = open(db());
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var original = store.save(scope, new Episode("Original scope"), SOURCE, TTL);
        clock.advance(Duration.ofSeconds(1));
        var wrongScopes = List.of(
                new MemoryScope(UUID.randomUUID(), scope.role(), scope.projectId(), Audience.ADULT),
                new MemoryScope(scope.profileId(), RoleDefinition.FREE_CONVERSATION, scope.projectId(), Audience.ADULT),
                new MemoryScope(scope.profileId(), scope.role(), Optional.of(UUID.randomUUID()), Audience.ADULT),
                new MemoryScope(scope.profileId(), scope.role(), Optional.empty(), Audience.ADULT),
                new MemoryScope(scope.profileId(), scope.role(), scope.projectId(), Audience.CHILD));
        for (var other : wrongScopes) {
            assertFalse(store.hasConsent(other));
            assertTrue(store.list(other, Kind.EPISODIC, 1).isEmpty());
            store.grantConsent(other, other.audience() == Audience.CHILD ? Consent.PARENTAL_OPT_IN : Consent.ADULT_OPT_IN);
            var saved = store.save(other, new Episode("Different scope"), SOURCE, TTL);
            assertEquals(List.of(saved), store.list(other, Kind.EPISODIC, 1));
            assertFalse(store.delete(other, original.id()));
            assertFalse(store.delete(scope, saved.id()));
        }
        assertEquals(List.of(original), store.list(scope, Kind.EPISODIC, 1));
    }

    @Test
    void listsTheLatestSaveFirstWhenTimestampsTie() throws Exception {
        var file = db();
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var earlier = store.save(scope, new Episode("Earlier lantern"), SOURCE, TTL);
        var latest = store.save(scope, new Episode("Latest lantern"), SOURCE, TTL);
        assertEquals(earlier.createdAt(), latest.createdAt());
        // Make UUID order conflict with save order, regardless of the generated values.
        execute(file, "UPDATE memory_records SET id = '00000000-0000-0000-0000-000000000000' WHERE id = '"
                + earlier.id() + "'");
        execute(file, "UPDATE memory_records SET id = 'ffffffff-ffff-ffff-ffff-ffffffffffff' WHERE id = '"
                + latest.id() + "'");
        execute(file, "VACUUM");

        var reopened = open(file);
        assertEquals("Latest lantern", reopened.list(scope, Kind.EPISODIC, 1).getFirst().content().text());
        assertEquals(List.of("Latest lantern", "Earlier lantern"), reopened.list(scope, Kind.EPISODIC, 2).stream()
                .map(record -> record.content().text()).toList());
    }

    @Test
    void migratesVersionOneRowsAndContinuesTheirSaveOrder() throws Exception {
        var file = db();
        createPrivateFixture(file);
        execute(file, """
                CREATE TABLE memory_consent (
                    scope TEXT PRIMARY KEY, grant_type TEXT NOT NULL, granted_at INTEGER NOT NULL
                ) STRICT
                """, """
                CREATE TABLE memory_records (
                    scope TEXT NOT NULL REFERENCES memory_consent(scope) ON DELETE CASCADE,
                    id TEXT NOT NULL, kind TEXT NOT NULL, profile_key TEXT, text TEXT NOT NULL,
                    origin TEXT NOT NULL, source_id TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
                    PRIMARY KEY (scope, id)
                ) STRICT
                """, "CREATE INDEX memory_by_scope_kind ON memory_records(scope, kind, created_at DESC, id)",
                "CREATE INDEX memory_by_expiry ON memory_records(expires_at)",
                "PRAGMA application_id = " + MemorySchema.APPLICATION_ID, "PRAGMA user_version = 1");

        var earlier = new MemoryRecord(new UUID(0, 0), new Episode("Legacy first"), SOURCE,
                clock.instant(), clock.instant().plus(TTL));
        var latest = new MemoryRecord(new UUID(-1, -1), new Episode("Legacy latest"), SOURCE,
                clock.instant(), clock.instant().plus(TTL));
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
                var grant = connection.prepareStatement("INSERT INTO memory_consent VALUES (?, 'ADULT_OPT_IN', ?)");
                var record = connection.prepareStatement("""
                        INSERT INTO memory_records VALUES (?, ?, 'EPISODIC', NULL, ?, ?, ?, ?, ?)
                        """)) {
            grant.setString(1, scope.storageKey());
            grant.setLong(2, clock.millis());
            grant.executeUpdate();
            for (var legacy : List.of(earlier, latest)) {
                record.setString(1, scope.storageKey());
                record.setString(2, legacy.id().toString());
                record.setString(3, legacy.content().text());
                record.setString(4, legacy.provenance().origin().name());
                record.setString(5, legacy.provenance().sourceId().toString());
                record.setLong(6, legacy.createdAt().toEpochMilli());
                record.setLong(7, legacy.expiresAt().toEpochMilli());
                record.executeUpdate();
            }
        }

        var migrated = open(file);
        assertEquals(MemorySchema.VERSION, integer(file, "PRAGMA user_version"));
        assertTrue(migrated.hasConsent(scope));
        assertEquals(List.of(latest, earlier), migrated.list(scope, Kind.EPISODIC, 3));
        var appended = migrated.save(scope, new Episode("Saved after migration"), SOURCE, TTL);
        assertEquals(List.of(appended, latest, earlier), open(file).list(scope, Kind.EPISODIC, 3));
        migrated.revokeConsent(scope);
        assertEquals(0, integer(file, "SELECT count(*) FROM memory_records"));
    }

    @Test
    void requiresParentalConsentAndRevocationRemovesOnlyThatScopesRecords() throws Exception {
        var file = db();
        var store = open(file);
        var child = new MemoryScope(scope.profileId(), RoleDefinition.COMIC_CREATOR_COACH,
                scope.projectId(), Audience.CHILD);
        assertThrows(IllegalArgumentException.class, () -> new MemoryScope(child.profileId(), child.role(),
                child.projectId(), Audience.ADULT));
        assertThrows(IllegalArgumentException.class, () -> store.grantConsent(child, Consent.ADULT_OPT_IN));
        assertThrows(IllegalArgumentException.class, () -> store.grantConsent(scope, Consent.PARENTAL_OPT_IN));
        assertThrows(IllegalStateException.class, () -> store.save(child, new Episode(MARKER), SOURCE, TTL));
        assertTrue(store.list(child, Kind.EPISODIC, 1).isEmpty());

        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var adultRecord = store.save(scope, new Episode("Adult fixture"), SOURCE, TTL);
        store.grantConsent(child, Consent.PARENTAL_OPT_IN);
        store.save(child, new Episode(MARKER), SOURCE, TTL);
        store.save(child, new Semantic("Child fiction fixture"), SOURCE, TTL);
        assertTrue(hasMarker(file));
        store.revokeConsent(child);
        store.revokeConsent(child);

        var reopened = open(file);
        assertFalse(reopened.hasConsent(child));
        assertFalse(hasMarker(file));
        assertThrows(IllegalStateException.class, () -> reopened.save(child, new Episode(MARKER), SOURCE, TTL));
        reopened.grantConsent(child, Consent.PARENTAL_OPT_IN);
        assertTrue(reopened.list(child, Kind.EPISODIC, 1).isEmpty());
        assertTrue(reopened.list(child, Kind.SEMANTIC, 1).isEmpty());
        assertEquals(List.of(adultRecord), reopened.list(scope, Kind.EPISODIC, 1));
    }

    @Test
    void purgesAtTheExpirationBoundaryAndDoesNotResurfaceAfterClockRollback() throws Exception {
        var file = db();
        var store = open(file);
        var otherScope = new MemoryScope(scope.profileId(), scope.role(), Optional.empty(), Audience.ADULT);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.grantConsent(otherScope, Consent.ADULT_OPT_IN);
        var shortLived = store.save(scope, new Episode(MARKER), SOURCE, Duration.ofMillis(1));
        store.save(otherScope, new Episode("Fictional detail from another scope"), SOURCE, Duration.ofMillis(1));
        assertEquals(List.of(shortLived), store.list(scope, Kind.EPISODIC, 1));
        clock.advance(Duration.ofMillis(1));
        assertTrue(store.list(scope, Kind.EPISODIC, 1).isEmpty());
        clock.advance(Duration.ofMillis(-1));
        assertTrue(open(file).list(scope, Kind.EPISODIC, 1).isEmpty());
        assertFalse(hasMarker(file));
        assertFalse(store.delete(scope, shortLived.id()));

        clock.advance(Duration.ofMillis(1));
        assertEquals(1, store.purgeExpired());
        assertEquals(0, store.purgeExpired());
    }

    @Test
    void deletesOneRecordAndPurgesExpiredRecordsAtReopen() throws Exception {
        var file = db();
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var deleted = store.save(scope, new Episode(MARKER), SOURCE, TTL);
        var expiring = store.save(scope, new Semantic("Short-lived"), SOURCE, Duration.ofMillis(1));
        var keeper = store.save(scope, new Profile("story.genre", "Adventure"), SOURCE, TTL);

        assertTrue(store.delete(scope, deleted.id()));
        assertFalse(store.delete(scope, deleted.id()));
        assertFalse(hasMarker(file));
        clock.advance(Duration.ofMillis(1));
        var reopened = open(file);
        assertFalse(reopened.delete(scope, expiring.id()));
        assertTrue(reopened.list(scope, Kind.EPISODIC, 1).isEmpty());
        assertEquals(List.of(keeper), reopened.list(scope, Kind.PROFILE, 1));
    }

    @Test
    void rejectsCorruptOrUnownedFilesWithoutReplacingThem() throws Exception {
        var file = db();
        createPrivateFixture(file);
        var bytes = "Invalid SQLite file with a synthetic marker".repeat(32).getBytes(StandardCharsets.UTF_8);
        Files.write(file, bytes);
        var failure = assertThrows(IOException.class, () -> open(file));
        assertArrayEquals(bytes, Files.readAllBytes(file));
        assertFalse(failure.toString().contains(directory.toString()));
        assertNull(failure.getCause());

        var unrelated = directory.resolve("other.sqlite");
        createPrivateFixture(unrelated);
        execute(unrelated, "CREATE TABLE other (value TEXT)");
        assertThrows(IOException.class, () -> open(unrelated));
        assertEquals(0, integer(unrelated, "PRAGMA user_version"));
        assertEquals(1, integer(unrelated, "SELECT count(*) FROM sqlite_schema WHERE name = 'other'"));
    }

    @Test
    void failsClosedOnFutureVersionsAndMissingSchema() throws Exception {
        var file = db();
        open(file);
        execute(file, "PRAGMA user_version = 999");
        assertThrows(IOException.class, () -> open(file));
        assertEquals(999, integer(file, "PRAGMA user_version"));

        execute(file, "PRAGMA user_version = " + MemorySchema.VERSION);
        execute(file, "DROP TABLE memory_consent");
        assertThrows(IOException.class, () -> open(file));
        assertEquals(0, integer(file, "SELECT count(*) FROM sqlite_schema WHERE name = 'memory_consent'"));
    }

    @Test
    void rejectsARestoredSchemaWithoutTheConsentCascade() throws Exception {
        var file = db();
        var store = open(file);
        var child = new MemoryScope(scope.profileId(), RoleDefinition.COMIC_CREATOR_COACH,
                scope.projectId(), Audience.CHILD);
        store.grantConsent(child, Consent.PARENTAL_OPT_IN);
        store.save(child, new Episode(MARKER), SOURCE, TTL);
        execute(file, "CREATE TABLE restored_memory_records AS SELECT * FROM memory_records");
        execute(file, "DROP TABLE memory_records");
        execute(file, "ALTER TABLE restored_memory_records RENAME TO memory_records");

        assertAll(
                () -> assertThrows(IOException.class, () -> open(file)),
                () -> assertThrows(IOException.class, () -> store.revokeConsent(child)),
                () -> assertThrows(IOException.class, () -> store.grantConsent(child, Consent.PARENTAL_OPT_IN)),
                () -> assertThrows(IOException.class, () -> store.list(child, Kind.EPISODIC, 1)),
                () -> assertEquals(1, integer(file, "SELECT count(*) FROM memory_consent")),
                () -> assertEquals(1, integer(file, "SELECT count(*) FROM memory_records")));
    }

    @Test
    void rejectsAnUpgradeWhileAnExistingStoreIsOpen() throws Exception {
        var file = db();
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var record = store.save(scope, new Episode(MARKER), SOURCE, TTL);
        int futureVersion = MemorySchema.VERSION + 1;
        execute(file, "PRAGMA user_version = " + futureVersion);

        assertAll(
                () -> assertThrows(IOException.class, () -> store.hasConsent(scope)),
                () -> assertThrows(IOException.class, () -> store.list(scope, Kind.EPISODIC, 1)),
                () -> assertThrows(IOException.class, () -> store.save(scope, new Episode("New text"), SOURCE, TTL)),
                () -> assertThrows(IOException.class, () -> store.delete(scope, record.id())),
                () -> assertThrows(IOException.class, () -> store.revokeConsent(scope)),
                () -> assertThrows(IOException.class, () -> store.grantConsent(scope, Consent.ADULT_OPT_IN)),
                () -> assertThrows(IOException.class, store::purgeExpired),
                () -> assertEquals(futureVersion, integer(file, "PRAGMA user_version")),
                () -> assertEquals(1, integer(file, "SELECT count(*) FROM memory_records")),
                () -> assertEquals(1, integer(file, "SELECT count(*) FROM memory_consent")));
    }

    @Test
    void failsClosedOnAnInvalidRecordWithoutEchoingItsContents() throws Exception {
        var file = db();
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.save(scope, new Episode(MARKER), SOURCE, TTL);
        execute(file, "UPDATE memory_records SET source_id = text");
        var failure = assertThrows(IOException.class, () -> store.list(scope, Kind.EPISODIC, 1));
        assertFalse(failure.toString().contains(MARKER));
        assertNull(failure.getCause());
        execute(file, "UPDATE memory_records SET source_id = '1-1-1-1-1'");
        assertThrows(IOException.class, () -> store.list(scope, Kind.EPISODIC, 1));
    }

    @Test
    void refreshesTheSchemaIfAnotherConnectionInitializedTheDatabase() throws Exception {
        var file = db();
        createPrivateFixture(file);
        try (var cached = DriverManager.getConnection("jdbc:sqlite:" + file);
                var sql = cached.createStatement()) {
            try (var tables = sql.executeQuery("SELECT name FROM sqlite_schema")) {
                assertFalse(tables.next());
            }
            open(file);
            sql.execute("BEGIN IMMEDIATE");
            MemorySchema.requireCompatible(sql);
            sql.execute("COMMIT");
        }
    }

    @Test
    void opensConcurrentlyAndSerializesSaveAgainstRevocation() throws Exception {
        var file = db();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CyclicBarrier(2);
            var firstOpen = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return open(file);
            });
            var secondOpen = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return open(file);
            });
            var first = firstOpen.get(10, TimeUnit.SECONDS);
            var second = secondOpen.get(10, TimeUnit.SECONDS);
            first.grantConsent(scope, Consent.ADULT_OPT_IN);

            var save = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    first.save(scope, new Episode(MARKER), SOURCE, TTL);
                } catch (IllegalStateException revoked) {
                    assertEquals("Memory consent is required for this scope", revoked.getMessage());
                }
                return null;
            });
            var revoke = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                second.revokeConsent(scope);
                return null;
            });
            save.get(10, TimeUnit.SECONDS);
            revoke.get(10, TimeUnit.SECONDS);
            assertFalse(first.hasConsent(scope));
            assertEquals(0, integer(file, "SELECT count(*) FROM memory_records"));
            assertFalse(hasMarker(file));
        }
    }

    @Test
    void createsPrivatePosixFilesAndDoesNotRecreateARemovedDatabase() throws Exception {
        var file = db();
        var store = open(file);
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file));
        }
        Files.delete(file);
        assertThrows(IOException.class, () -> store.hasConsent(scope));
        assertFalse(Files.exists(file));
    }

    @Test
    void rejectsAReadablePreExistingPosixFileBeforeInitializingIt() throws Exception {
        var file = db();
        assumeTrue(file.getFileSystem().supportedFileAttributeViews().contains("posix"));
        var sharedPermissions = PosixFilePermissions.fromString("rw-r--r--");
        Files.createFile(file);
        Files.setPosixFilePermissions(file, sharedPermissions);

        assertThrows(IOException.class, () -> open(file));
        assertEquals(0L, Files.size(file));
        assertEquals(sharedPermissions, Files.getPosixFilePermissions(file));
    }

    @Test
    void rejectsOperationsIfPosixPermissionsBecomeShared() throws Exception {
        var file = db();
        assumeTrue(file.getFileSystem().supportedFileAttributeViews().contains("posix"));
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));

        assertThrows(IOException.class, () -> store.save(scope, new Episode(MARKER), SOURCE, TTL));
        assertEquals(0, integer(file, "SELECT count(*) FROM memory_records"));
    }

    @Test
    void validatesContentTtlAndQueryBounds() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new Episode(" "));
        assertThrows(IllegalArgumentException.class, () -> new Episode("a".repeat(4097)));
        assertThrows(IllegalArgumentException.class, () -> new Episode("a\0b"));
        assertThrows(IllegalArgumentException.class, () -> new Episode("\ud800"));
        assertThrows(IllegalArgumentException.class, () -> new Profile("Invalid Key", "Adventure"));
        var store = open(db());
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        for (var ttl : List.of(Duration.ZERO, Duration.ofMillis(-1), Duration.ofNanos(999), Duration.ofSeconds(Long.MAX_VALUE))) {
            assertThrows(IllegalArgumentException.class, () -> store.save(scope, new Episode(MARKER), SOURCE, ttl));
        }
        assertThrows(IllegalArgumentException.class, () -> store.list(scope, Kind.EPISODIC, 0));
        assertThrows(IllegalArgumentException.class, () -> store.list(scope, Kind.EPISODIC, MemoryStore.MAX_LIST_SIZE + 1));
        assertTrue(store.list(scope, Kind.EPISODIC, 1).isEmpty());
    }

    private SqliteMemoryStore open(Path file) throws IOException {
        return new SqliteMemoryStore(file, clock);
    }

    private Path db() {
        return directory.resolve("memory.sqlite");
    }

    private boolean hasMarker(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).contains(MARKER);
    }

    private void createPrivateFixture(Path file) throws IOException {
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(file);
        }
    }

    private void execute(Path file, String... statements) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
                var statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private int integer(Path file, String sql) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
                var statement = connection.createStatement();
                var rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }

        void advance(Duration duration) {
            now = now.plus(duration);
        }
    }
}
