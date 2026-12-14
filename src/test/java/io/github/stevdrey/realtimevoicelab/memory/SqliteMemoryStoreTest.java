package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.io.InterruptedIOException;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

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
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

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
    void migratesVersionOneWithoutReembeddingOrLosingTextAndRunsOfflineInBackground() throws Exception {
        var store = open(db());
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var saved = store.save(scope, new Semantic(MARKER), SOURCE, TTL);
        execute(db(), "ALTER TABLE memory_records DROP COLUMN embedding",
                "ALTER TABLE memory_records DROP COLUMN embedding_dimensions",
                "ALTER TABLE memory_records DROP COLUMN embedding_model", "PRAGMA user_version = 1");
        var migrated = open(db());
        assertEquals(List.of(saved), migrated.list(scope, Kind.SEMANTIC, 1));
        var fake = new EmbeddingProvider.Fake(12);
        try (var worker = new EmbeddingWorker(fake, migrated)) {
            var vector = worker.embed(MARKER).get(3, TimeUnit.SECONDS);
            assertArrayEquals(fake.embed(MARKER).encode(), vector.encode());
            assertTrue(worker.search(scope, Kind.SEMANTIC, vector, 1).get(3, TimeUnit.SECONDS).isEmpty());
            assertTrue(worker.put(scope, Kind.SEMANTIC, saved.id(), vector).get(3, TimeUnit.SECONDS));
            assertEquals(48, integer(db(), "SELECT length(embedding) FROM memory_records"));
            assertEquals(saved.id(), worker.search(scope, Kind.SEMANTIC, vector, 1)
                    .get(3, TimeUnit.SECONDS).getFirst().id());
        }
        assertEquals(1, open(db()).search(scope, Kind.SEMANTIC, fake.embed(MARKER), 1).size());
    }

    @Test
    void failedVersionOneMigrationRollsBackEarlierColumnsAndPreservesFile() throws Exception {
        var file = db();
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var saved = store.save(scope, new Semantic(MARKER), SOURCE, TTL);
        // The first ALTER can add embedding_model, but the second collides with embedding_dimensions.
        execute(file, "ALTER TABLE memory_records DROP COLUMN embedding",
                "ALTER TABLE memory_records DROP COLUMN embedding_model", "PRAGMA user_version = 1");
        var before = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> open(file));
        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(1, integer(file, "PRAGMA user_version"));
        assertEquals(0, integer(file, """
                SELECT count(*) FROM pragma_table_info('memory_records') WHERE name IN ('embedding_model', 'embedding')
                """));
        assertEquals(1, integer(file, "SELECT count(*) FROM memory_consent"));
        assertEquals(1, integer(file, "SELECT count(*) FROM memory_records"));

        // Remove only the injected conflict and retry the migration on the same file.
        execute(file, "ALTER TABLE memory_records DROP COLUMN embedding_dimensions");
        var migrated = open(file);
        assertEquals(MemorySchema.VERSION, integer(file, "PRAGMA user_version"));
        assertTrue(migrated.hasConsent(scope));
        assertEquals(List.of(saved), migrated.list(scope, Kind.SEMANTIC, 1));
    }

    @Test
    void exactCosineOrdersTiesBeforeTruncationAndRejectsMixedOrCorruptVectors() throws Exception {
        var store = open(db());
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var space = new Embedding.Space("test", 2);
        var query = new Embedding(space, 1, 0);
        var tied = new ArrayList<UUID>();
        for (int scale : new int[]{1, 2, 3, -1}) {
            var saved = store.save(scope, new Semantic(MARKER), SOURCE, TTL);
            assertTrue(store.put(scope, Kind.SEMANTIC, saved.id(), new Embedding(space, scale, 0)));
            if (scale > 0) {
                tied.add(saved.id());
            }
        }
        var middle = store.save(scope, new Semantic(MARKER), SOURCE, TTL);
        assertTrue(store.put(scope, Kind.SEMANTIC, middle.id(), new Embedding(space, 3, 4)));
        var reopened = open(db());
        assertEquals(tied.stream().sorted(Comparator.comparing(UUID::toString)).limit(2).toList(),
                reopened.search(scope, Kind.SEMANTIC, query, 2).stream().map(VectorStore.Match::id).toList());
        assertEquals(List.of(1.0, 1.0, 1.0, 0.6, -1.0), reopened.search(scope, Kind.SEMANTIC, query, 10)
                .stream().map(VectorStore.Match::cosine).toList());
        for (var other : List.of(new Embedding(new Embedding.Space("test", 1), 1),
                new Embedding(new Embedding.Space("another", 2), 1, 0))) {
            assertThrows(IllegalArgumentException.class, () -> store.search(scope, Kind.SEMANTIC, other, 1));
            assertThrows(IllegalArgumentException.class, () -> store.put(scope, Kind.SEMANTIC, middle.id(), other));
        }
        assertThrows(IllegalArgumentException.class, () -> store.search(scope, Kind.SEMANTIC, query, 0));
        assertThrows(IllegalArgumentException.class, () -> store.search(scope, Kind.SEMANTIC, query, 501));
        execute(db(), "UPDATE memory_records SET embedding = zeroblob(8)");
        assertThrows(IOException.class, () -> store.search(scope, Kind.SEMANTIC, query, 1));
    }

    @Test
    void lateWritesAfterSpaceChangeIgnoreDeletedAndExpiredTargets() throws Exception {
        var store = open(db());
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var oldVector = new EmbeddingProvider.Fake(4).embed(MARKER);
        var deleted = store.save(scope, new Semantic("Moon"), SOURCE, TTL);
        var expired = store.save(scope, new Semantic("Star"), SOURCE, TTL);
        assertTrue(store.put(scope, Kind.SEMANTIC, deleted.id(), oldVector));
        assertTrue(store.put(scope, Kind.SEMANTIC, expired.id(), oldVector));
        assertTrue(store.delete(scope, deleted.id()));
        clock.advance(TTL);

        var current = store.save(scope, new Semantic("Sun"), SOURCE, TTL);
        var newVector = new EmbeddingProvider.Fake(8).embed("Sun");
        assertTrue(store.put(scope, Kind.SEMANTIC, current.id(), newVector));
        var neighbor = store.save(scope, new Semantic("Cloud"), SOURCE, TTL);
        assertTrue(store.put(scope, Kind.SEMANTIC, neighbor.id(), newVector));
        assertFalse(store.put(scope, Kind.SEMANTIC, deleted.id(), oldVector));
        assertFalse(store.put(scope, Kind.SEMANTIC, expired.id(), oldVector));
        assertThrows(IllegalArgumentException.class, () -> store.put(scope, Kind.SEMANTIC, current.id(), oldVector));
        assertEquals(Set.of(current.id(), neighbor.id()), store.search(scope, Kind.SEMANTIC, newVector, 10)
                .stream().map(VectorStore.Match::id).collect(Collectors.toSet()));
    }

    @Test
    void replacesTheOnlyIndexedVectorWithAnotherSpace() throws Exception {
        var store = open(db());
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var saved = store.save(scope, new Semantic(MARKER), SOURCE, TTL);
        assertTrue(store.put(scope, Kind.SEMANTIC, saved.id(), new EmbeddingProvider.Fake(4).embed(MARKER)));
        var replacement = new EmbeddingProvider.Fake(8).embed(MARKER);
        assertTrue(store.put(scope, Kind.SEMANTIC, saved.id(), replacement));
        assertEquals(saved.id(), store.search(scope, Kind.SEMANTIC, replacement, 1).getFirst().id());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void incompatibleVectorOperationsStillCommitObservedExpirations(boolean expiresBetweenPurges) throws Exception {
        var store = open(db());
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var indexed = store.save(scope, new Semantic("Sun"), SOURCE, TTL);
        var target = store.save(scope, new Semantic("Moon"), SOURCE, TTL);
        var vector = new EmbeddingProvider.Fake(4).embed("Sun");
        var incompatible = new EmbeddingProvider.Fake(8).embed("Moon");
        assertTrue(store.put(scope, Kind.SEMANTIC, indexed.id(), vector));
        for (Executable operation : List.<Executable>of(
                () -> store.search(scope, Kind.SEMANTIC, incompatible, 1),
                () -> store.put(scope, Kind.SEMANTIC, target.id(), incompatible))) {
            store.save(scope, new Episode(MARKER), SOURCE, Duration.ofMillis(1));
            if (expiresBetweenPurges) {
                clock.advanceAfterNextRead(Duration.ofMillis(1));
            } else {
                clock.advance(Duration.ofMillis(1));
            }
            assertThrows(IllegalArgumentException.class, operation);
            clock.advance(Duration.ofMillis(-1));
            assertTrue(store.list(scope, Kind.EPISODIC, 1).isEmpty());
        }
    }

    @Test
    void interruptedVectorWriteKeepsTheSecondPurgeButRollsBackTheAttachment() throws Exception {
        var store = open(db());
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var target = store.save(scope, new Semantic("Moon"), SOURCE, TTL);
        var vector = new EmbeddingProvider.Fake(4).embed("Moon");
        store.save(scope, new Episode(MARKER), SOURCE, Duration.ofMillis(1));
        clock.advanceAfterNextRead(Duration.ofMillis(1));
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> store.put(scope, Kind.SEMANTIC, target.id(), vector));
        } finally {
            Thread.interrupted();
        }
        clock.advance(Duration.ofMillis(-1));
        assertTrue(store.list(scope, Kind.EPISODIC, 1).isEmpty());
        assertTrue(store.search(scope, Kind.SEMANTIC, vector, 1).isEmpty());
    }

    @Test
    void interruptionCancelsVectorWorkButNotDeletionOrRevocation() throws Exception {
        var store = open(db());
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var kept = store.save(scope, new Semantic(MARKER), SOURCE, TTL);
        var deleted = store.save(scope, new Semantic("Moon"), SOURCE, TTL);
        var vector = new EmbeddingProvider.Fake(4).embed(MARKER);
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> store.put(scope, Kind.SEMANTIC, kept.id(), vector));
            assertThrows(InterruptedIOException.class, () -> store.search(scope, Kind.SEMANTIC, vector, 1));
            assertEquals(0, integer(db(), "SELECT count(*) FROM memory_records WHERE embedding IS NOT NULL"));
            assertTrue(store.delete(scope, deleted.id()));
            store.revokeConsent(scope);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertFalse(store.hasConsent(scope));
        assertEquals(0, integer(db(), "SELECT count(*) FROM memory_records"));
    }

    @ParameterizedTest
    @EnumSource(ScopeDifference.class)
    void isolatesVectorWritesAndRanksWithinScopeBeforeTopK(ScopeDifference difference) throws Exception {
        var store = open(db());
        var other = otherScope(difference);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.grantConsent(other, other.audience() == Audience.CHILD ? Consent.PARENTAL_OPT_IN : Consent.ADULT_OPT_IN);
        var first = store.save(scope, new Semantic("Sun"), SOURCE, TTL);
        var second = store.save(other, new Semantic("Moon"), SOURCE, TTL);
        var space = new Embedding.Space("test", 2);
        var sun = new Embedding(space, 1, 0);
        var moon = new Embedding(space, 0, 1);
        assertTrue(store.put(scope, Kind.SEMANTIC, first.id(), sun));
        assertTrue(store.put(other, Kind.SEMANTIC, second.id(), moon));
        assertFalse(store.put(other, Kind.SEMANTIC, first.id(), moon));
        assertFalse(store.put(scope, Kind.SEMANTIC, second.id(), sun));

        // The perfect match for each query belongs to the other scope.
        assertEquals(List.of(new VectorStore.Match(first.id(), 0.0)), store.search(scope, Kind.SEMANTIC, moon, 1));
        assertEquals(List.of(new VectorStore.Match(second.id(), 0.0)), store.search(other, Kind.SEMANTIC, sun, 1));
        assertEquals(List.of(new VectorStore.Match(first.id(), 1.0)), store.search(scope, Kind.SEMANTIC, sun, 1));
        assertEquals(List.of(new VectorStore.Match(second.id(), 1.0)), store.search(other, Kind.SEMANTIC, moon, 1));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void removesVectorBytesFromActiveFileOnDeleteOrRevocation(boolean revoke) throws Exception {
        var file = db();
        var store = open(file);
        var other = otherScope(ScopeDifference.PROFILE);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.grantConsent(other, Consent.ADULT_OPT_IN);
        var target = store.save(scope, new Semantic("Sun"), SOURCE, TTL);
        var control = store.save(other, new Semantic("Moon"), SOURCE, TTL);
        var space = new Embedding.Space("test", 4);
        var marker = new Embedding(space, 1.2345f, -6.7891f, 11.1213f, -14.1516f);
        var retained = new Embedding(space, -17.1819f, 20.2122f, -23.2425f, 26.2728f);
        assertTrue(store.put(scope, Kind.SEMANTIC, target.id(), marker));
        assertTrue(store.put(other, Kind.SEMANTIC, control.id(), retained));
        assertTrue(hasVectorBytes(file, marker));
        assertTrue(hasVectorBytes(file, retained));

        if (revoke) {
            store.revokeConsent(scope);
        } else {
            assertTrue(store.delete(scope, target.id()));
        }
        assertFalse(hasVectorBytes(file, marker));
        assertTrue(hasVectorBytes(file, retained));
        assertTrue(store.search(scope, Kind.SEMANTIC, marker, 1).isEmpty());
        assertEquals(control.id(), store.search(other, Kind.SEMANTIC, retained, 1).getFirst().id());
    }

    private boolean hasVectorBytes(Path file, Embedding vector) throws IOException {
        var bytes = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
        return bytes.contains(new String(vector.encode(), StandardCharsets.ISO_8859_1));
    }

    @Test
    void filtersBeforeRankingAndCannotRestoreDeletedExpiredOrRevokedVectors() throws Exception {
        var store = open(db());
        var other = new MemoryScope(scope.profileId(), scope.role(), Optional.empty(), Audience.ADULT);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.grantConsent(other, Consent.ADULT_OPT_IN);
        var vector = new EmbeddingProvider.Fake(4).embed(MARKER);
        var saved = store.save(scope, new Semantic(MARKER), SOURCE, TTL);
        assertFalse(store.put(other, Kind.SEMANTIC, saved.id(), vector));
        assertFalse(store.put(scope, Kind.EPISODIC, saved.id(), vector));
        assertTrue(store.put(scope, Kind.SEMANTIC, saved.id(), vector));
        assertTrue(store.search(other, Kind.SEMANTIC, vector, 1).isEmpty());
        assertTrue(store.search(scope, Kind.EPISODIC, vector, 1).isEmpty());
        clock.advance(TTL);
        assertTrue(store.search(scope, Kind.SEMANTIC, vector, 1).isEmpty());
        clock.advance(TTL.negated());
        assertFalse(store.put(scope, Kind.SEMANTIC, saved.id(), vector));
        var deleted = store.save(scope, new Semantic(MARKER), SOURCE, TTL);
        assertTrue(store.put(scope, Kind.SEMANTIC, deleted.id(), vector));
        assertTrue(store.delete(scope, deleted.id()));
        assertTrue(store.search(scope, Kind.SEMANTIC, vector, 1).isEmpty());
        var revoked = store.save(scope, new Semantic(MARKER), SOURCE, TTL);
        assertTrue(store.put(scope, Kind.SEMANTIC, revoked.id(), vector));
        store.revokeConsent(scope);
        assertFalse(store.put(scope, Kind.SEMANTIC, revoked.id(), vector));
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        assertTrue(store.search(scope, Kind.SEMANTIC, vector, 1).isEmpty());
    }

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
        for (var difference : ScopeDifference.values()) {
            var other = otherScope(difference);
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

    private enum ScopeDifference { PROFILE, ROLE, PROJECT, NO_PROJECT, AUDIENCE }

    private MemoryScope otherScope(ScopeDifference difference) {
        return switch (difference) {
            case PROFILE -> new MemoryScope(UUID.randomUUID(), scope.role(), scope.projectId(), scope.audience());
            case ROLE -> new MemoryScope(scope.profileId(), RoleDefinition.FREE_CONVERSATION,
                    scope.projectId(), scope.audience());
            case PROJECT -> new MemoryScope(scope.profileId(), scope.role(), Optional.of(UUID.randomUUID()), scope.audience());
            case NO_PROJECT -> new MemoryScope(scope.profileId(), scope.role(), Optional.empty(), scope.audience());
            case AUDIENCE -> new MemoryScope(scope.profileId(), scope.role(), scope.projectId(), Audience.CHILD);
        };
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

        clock.advance(Duration.ofMinutes(-1));
        reopened.save(scope, new Episode("Saved after clock rollback"), SOURCE, TTL);
        assertEquals("Saved after clock rollback", reopened.list(scope, Kind.EPISODIC, 1).getFirst().content().text());
    }

    @Test
    void replacesAProfileValueForTheSameKey() throws Exception {
        var file = db();
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.save(scope, new Profile("story.palette", MARKER), SOURCE, TTL);
        var genre = store.save(scope, new Profile("story.genre", "Adventure"), SOURCE, TTL);
        var palette = store.save(scope, new Profile("story.palette", "Teal"), SOURCE, TTL);

        assertEquals(List.of(palette, genre), open(file).list(scope, Kind.PROFILE, 10));
        assertFalse(hasMarker(file));
    }

    @Test
    void replacesAProfileKeyOnlyInItsExactScope() throws Exception {
        var file = db();
        var store = open(file);
        var other = new MemoryScope(UUID.randomUUID(), scope.role(), Optional.of(UUID.randomUUID()), Audience.ADULT);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.grantConsent(other, Consent.ADULT_OPT_IN);
        store.save(scope, new Profile("story.palette", "Indigo"), SOURCE, TTL);
        var otherPalette = store.save(other, new Profile("story.palette", "Gold"), SOURCE, TTL);
        var replaced = store.save(scope, new Profile("story.palette", "Teal"), SOURCE, TTL);

        var reopened = open(file);
        assertEquals(List.of(replaced), reopened.list(scope, Kind.PROFILE, 10));
        assertEquals(List.of(otherPalette), reopened.list(other, Kind.PROFILE, 10));
    }

    @Test
    void concurrentProfileSavesKeepTheLastWriteAndAnIndependentKey() throws Exception {
        var file = db();
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var genre = store.save(scope, new Profile("story.genre", "Adventure"), SOURCE, TTL);
        var sequence = new AtomicLong();
        var writeClock = new TestClock() {
            @Override
            public Instant instant() {
                // save samples the clock after acquiring the write reservation.
                return super.instant().plusMillis(sequence.getAndIncrement());
            }
        };
        var first = new SqliteMemoryStore(file, writeClock);
        var second = new SqliteMemoryStore(file, writeClock);
        var start = new CyclicBarrier(2);
        Callable<MemoryRecord> saveTeal = () -> {
            start.await(5, TimeUnit.SECONDS);
            return first.save(scope, new Profile("story.palette", "Teal"), SOURCE, TTL);
        };
        Callable<MemoryRecord> saveGold = () -> {
            start.await(5, TimeUnit.SECONDS);
            return second.save(scope, new Profile("story.palette", "Gold"), SOURCE, TTL);
        };
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var teal = workers.submit(saveTeal);
            var gold = workers.submit(saveGold);
            var savedTeal = teal.get(10, TimeUnit.SECONDS);
            var savedGold = gold.get(10, TimeUnit.SECONDS);
            assertNotEquals(savedTeal.createdAt(), savedGold.createdAt());
            var last = savedTeal.createdAt().isAfter(savedGold.createdAt()) ? savedTeal : savedGold;
            assertEquals(List.of(last, genre), open(file).list(scope, Kind.PROFILE, 10));
        }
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

    @ParameterizedTest
    @EnumSource(SchemaDamage.class)
    void rejectsRestoredSchemasWithIncompatibleKeysOrVectorTypes(SchemaDamage damage) throws Exception {
        var file = db();
        var store = open(file);
        var child = new MemoryScope(scope.profileId(), RoleDefinition.COMIC_CREATOR_COACH,
                scope.projectId(), Audience.CHILD);
        var anotherAdult = new MemoryScope(scope.profileId(), scope.role(), Optional.empty(), Audience.ADULT);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.grantConsent(child, Consent.PARENTAL_OPT_IN);
        var record = store.save(scope, new Profile("story.palette", MARKER), SOURCE, TTL);
        var childRecord = store.save(child, new Profile("story.genre", "Fictional adventure"), SOURCE, TTL);
        store.save(scope, new Episode("Expiring story detail"), SOURCE, Duration.ofMillis(1));
        var valid = open(file);
        assertEquals(List.of(record), valid.list(scope, Kind.PROFILE, 1));
        assertEquals(List.of(childRecord), valid.list(child, Kind.PROFILE, 1));

        restoreWithSchemaDamage(file, damage);
        assertEquals(MemorySchema.APPLICATION_ID, integer(file, "PRAGMA application_id"));
        assertEquals(MemorySchema.VERSION, integer(file, "PRAGMA user_version"));
        assertEquals(1, integer(file, "SELECT count(*) FROM pragma_foreign_key_list('memory_records')"));
        var restoredBytes = Files.readAllBytes(file);
        clock.advance(Duration.ofMillis(1));

        assertAll(
                () -> assertThrows(IOException.class, () -> open(file)),
                () -> assertThrows(IOException.class, () -> store.hasConsent(scope)),
                () -> assertThrows(IOException.class, () -> store.list(scope, Kind.PROFILE, 1)),
                () -> assertThrows(IOException.class,
                        () -> store.save(child, new Profile("story.palette", "Teal"), SOURCE, TTL)),
                () -> assertThrows(IOException.class, () -> store.grantConsent(anotherAdult, Consent.ADULT_OPT_IN)),
                () -> assertThrows(IOException.class, () -> store.delete(scope, record.id())),
                () -> assertThrows(IOException.class, () -> store.revokeConsent(scope)),
                () -> assertArrayEquals(restoredBytes, Files.readAllBytes(file)),
                () -> assertEquals(3, integer(file, "SELECT count(*) FROM memory_records")),
                () -> assertEquals(2, integer(file, "SELECT count(*) FROM memory_consent")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsTextEvenWhenItsBytesFormAValidVector(boolean strictAny) throws Exception {
        var file = db();
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.save(scope, new Semantic(MARKER), SOURCE, TTL);
        if (strictAny) {
            restoreTable(file, "memory_records", "embedding BLOB", "embedding ANY");
        } else {
            // Keep the declared BLOB type while allowing SQLite to store a different storage class.
            restoreTable(file, "memory_records", ") STRICT", ")");
        }
        execute(file, """
                UPDATE memory_records SET embedding_model = 'test', embedding_dimensions = 2, embedding = 'ABCDEFGH'
                """);
        assertEquals(1, integer(file, "SELECT typeof(embedding) = 'text' FROM memory_records"));
        var bytes = Files.readAllBytes(file);
        var query = new Embedding(new Embedding.Space("test", 2), 1, 0);
        assertThrows(IOException.class, () -> store.search(scope, Kind.SEMANTIC, query, 1));
        if (strictAny) {
            assertThrows(IOException.class, () -> open(file));
        }
        assertArrayEquals(bytes, Files.readAllBytes(file));
    }

    @Test
    void acceptsLittleEndianBlobAndSkipsUnindexedNullTriplet() throws Exception {
        var file = db();
        var store = open(file);
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var indexed = store.save(scope, new Semantic("Sun"), SOURCE, TTL);
        execute(file, """
                UPDATE memory_records SET embedding_model = 'test', embedding_dimensions = 2,
                    embedding = X'4142434445464748'
                """);
        store.save(scope, new Semantic("Moon"), SOURCE, TTL);
        assertEquals(1, integer(file, "SELECT count(*) FROM memory_records WHERE typeof(embedding) = 'blob'"));
        assertEquals(1, integer(file, """
                SELECT count(*) FROM memory_records WHERE embedding IS NULL
                    AND embedding_model IS NULL AND embedding_dimensions IS NULL
                """));
        var query = new Embedding(new Embedding.Space("test", 2), 781.0352172851562f, 204057.078125f);
        var results = open(file).search(scope, Kind.SEMANTIC, query, 2);
        assertEquals(1, results.size());
        assertEquals(indexed.id(), results.getFirst().id());
        assertEquals(1, results.getFirst().cosine(), 1e-15);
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

    private void restoreWithSchemaDamage(Path file, SchemaDamage damage) throws Exception {
        restoreTable(file, damage.table, damage.clause, damage.replacement);
        switch (damage) {
            case PARTIAL_PROFILE_KEY -> execute(file, """
                    CREATE UNIQUE INDEX partial_profile_key ON memory_records(scope, profile_key) WHERE text = 'Teal'
                    """);
            case EXTRA_PARTIAL_PROFILE_KEY -> execute(file, """
                    CREATE UNIQUE INDEX global_partial_key ON memory_records(profile_key) WHERE kind = 'PROFILE'
                    """);
            case EXTRA_EXPRESSION_PROFILE_KEY -> execute(file, """
                    CREATE UNIQUE INDEX global_expression_key ON memory_records(lower(profile_key))
                    """);
            default -> {}
        }
    }

    private void restoreTable(Path file, String table, String clause, String replacement) throws Exception {
        String ddl;
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
                var query = connection.prepareStatement("SELECT sql FROM sqlite_schema WHERE type = 'table' AND name = ?")) {
            query.setString(1, table);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                ddl = rows.getString(1);
            }
        }
        assertTrue(ddl.contains(clause));
        String restored = "restored_" + table;
        execute(file, "PRAGMA foreign_keys = OFF",
                ddl.replace("CREATE TABLE " + table, "CREATE TABLE " + restored)
                        .replace(clause, replacement),
                "INSERT INTO " + restored + " SELECT * FROM " + table,
                "DROP TABLE " + table,
                "ALTER TABLE " + restored + " RENAME TO " + table);
        if ("memory_records".equals(table)) {
            execute(file, "CREATE INDEX memory_by_scope_kind ON memory_records(scope, kind, save_order DESC)",
                    "CREATE INDEX memory_by_expiry ON memory_records(expires_at)");
        }
    }

    private enum SchemaDamage {
        MODEL_ANY("memory_records", "embedding_model TEXT", "embedding_model ANY"),
        DIMENSIONS_REAL("memory_records", "embedding_dimensions INTEGER", "embedding_dimensions REAL"),
        EMBEDDING_ANY("memory_records", "embedding BLOB", "embedding ANY"),
        MISSING_SAVE_ORDER_KEY("memory_records", "save_order INTEGER PRIMARY KEY", "save_order INTEGER"),
        NON_ALIAS_SAVE_ORDER_KEY("memory_records", "save_order INTEGER PRIMARY KEY", "save_order INTEGER PRIMARY KEY DESC"),
        MISSING_RECORD_KEY("memory_records", "UNIQUE (scope, id),", ""),
        MISSING_PROFILE_KEY("memory_records", "UNIQUE (scope, profile_key),", ""),
        PARTIAL_PROFILE_KEY("memory_records", "UNIQUE (scope, profile_key),", ""),
        MISSING_CONSENT_KEY("memory_consent", "scope TEXT PRIMARY KEY", "scope TEXT NOT NULL UNIQUE"),
        GLOBAL_PROFILE_KEY("memory_records", "UNIQUE (scope, profile_key),",
                "UNIQUE (scope, profile_key), UNIQUE (profile_key),"),
        GLOBAL_REPLACING_PROFILE_KEY("memory_records", "UNIQUE (scope, profile_key),",
                "UNIQUE (scope, profile_key), UNIQUE (profile_key) ON CONFLICT REPLACE,"),
        EXTRA_PARTIAL_PROFILE_KEY("memory_records", "UNIQUE (scope, profile_key),", "UNIQUE (scope, profile_key),"),
        EXTRA_EXPRESSION_PROFILE_KEY("memory_records", "UNIQUE (scope, profile_key),", "UNIQUE (scope, profile_key),"),
        GLOBAL_REPLACING_GRANT_TYPE("memory_consent", "granted_at INTEGER NOT NULL",
                "granted_at INTEGER NOT NULL, UNIQUE (grant_type) ON CONFLICT REPLACE");

        private final String table;
        private final String clause;
        private final String replacement;

        SchemaDamage(String table, String clause, String replacement) {
            this.table = table;
            this.clause = clause;
            this.replacement = replacement;
        }
    }

    private static class TestClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");
        private Duration nextStep = Duration.ZERO;

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() {
            var sampled = now;
            now = now.plus(nextStep);
            nextStep = Duration.ZERO;
            return sampled;
        }

        void advanceAfterNextRead(Duration duration) {
            nextStep = duration;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }
    }
}
