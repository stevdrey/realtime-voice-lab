package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Episode;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Origin;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Profile;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Provenance;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Semantic;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRetrieval.Hit;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRetrieval.Limits;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRetrieval.Results;
import io.github.stevdrey.realtimevoicelab.memory.MemoryScope.Audience;
import io.github.stevdrey.realtimevoicelab.memory.MemoryStore.Consent;
import io.github.stevdrey.realtimevoicelab.realtime.RoleDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MemoryExplorerTest {
    @TempDir Path directory;
    private final MemoryScope scope = new MemoryScope(UUID.randomUUID(), RoleDefinition.ENGLISH_COACH,
            Optional.of(UUID.randomUUID()), Audience.ADULT);
    private final Provenance source = new Provenance(Origin.OPERATOR_REVIEWED, UUID.randomUUID());
    private final Embedding.Space space = new Embedding.Space("fixture", 2);
    private final Embedding query = new Embedding(space, 1, 0);

    @Test
    void hydratesOnlyTheEligibleTopKWithProvenanceEvenBeyondTheFirstPage() throws Exception {
        var store = open();
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var target = store.addIndexed(scope, new Semantic("moon"), source, Duration.ofDays(1),
                new Embedding(space, 3, 4));
        for (var other : List.of(
                new MemoryScope(UUID.randomUUID(), scope.role(), scope.projectId(), Audience.ADULT),
                new MemoryScope(scope.profileId(), RoleDefinition.FREE_CONVERSATION, scope.projectId(), Audience.ADULT),
                new MemoryScope(scope.profileId(), scope.role(), Optional.empty(), Audience.ADULT),
                new MemoryScope(scope.profileId(), scope.role(), Optional.of(UUID.randomUUID()), Audience.ADULT),
                new MemoryScope(scope.profileId(), scope.role(), scope.projectId(), Audience.CHILD))) {
            store.grantConsent(other, Consent.requiredFor(other));
            store.addIndexed(other, new Semantic("outside"), source, Duration.ofDays(1), query);
            assertFalse(store.editIndexed(other, Kind.SEMANTIC, target.id(), "changed", query));
            assertFalse(store.delete(other, target.id()));
        }
        store.addIndexed(scope, new Episode("episode"), source, Duration.ofDays(1), query);
        store.save(scope, new Semantic("unindexed"), source, Duration.ofDays(1));
        assertEquals(List.of(target), store.list(scope, Kind.SEMANTIC, 1, 1));
        var limits = new Limits(1, 0.6, 4);
        assertEquals(new Results(List.of(new Hit(target, 0.6)), 0), store.retrieve(scope, Kind.SEMANTIC, query, limits));
        assertTrue(store.retrieve(scope, Kind.SEMANTIC, query, new Limits(1, 0.61, 4)).hits().isEmpty());
        store.revokeConsent(scope);
        assertTrue(store.retrieve(scope, Kind.SEMANTIC, query, limits).hits().isEmpty());
    }

    @Test
    void skipsOversizedRecordsWithoutSplittingUnicodeOrExceedingTheTotalBudget() throws Exception {
        var store = open();
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        store.addIndexed(scope, new Profile("large", "🌒"), source, Duration.ofDays(1), query);
        var small = store.addIndexed(scope, new Profile("a", "é"), source, Duration.ofDays(1),
                new Embedding(space, 3, 4));
        store.addIndexed(scope, new Profile("b", "c"), source, Duration.ofDays(1), new Embedding(space, 0, 1));
        assertEquals(new Results(List.of(new Hit(small, 0.6)), 2),
                store.retrieve(scope, Kind.PROFILE, query, new Limits(3, 0, 4)));
        assertEquals(new Results(List.of(), 1), store.retrieve(scope, Kind.PROFILE, query, new Limits(1, 0, 8)));
        assertThrows(IllegalArgumentException.class, () -> new Limits(1, Double.NaN, 1));
        assertThrows(IllegalArgumentException.class, () -> new Limits(1, 1.01, 1));
        assertThrows(IllegalArgumentException.class, () -> new Limits(0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Limits(1, 0, 0));
    }

    @Test
    void editKeepsSourceAndExpiryAndFencesLateWritesAndStaleActions() throws Exception {
        var explorer = new MemoryExplorer(directory, scope);
        explorer.enable(Consent.ADULT_OPT_IN);
        var saved = explorer.add(new Profile("language", "Italian"));
        var conflict = assertThrows(MemoryStore.DuplicateProfileKeyException.class,
                () -> explorer.add(new Profile("language", "French")));
        assertEquals(saved.id(), conflict.existingId());
        assertTrue(explorer.edit(Kind.PROFILE, saved.id(), "Italian"));
        assertEquals(List.of(saved), explorer.browse(Kind.PROFILE, 5, 0));
        assertTrue(explorer.edit(Kind.PROFILE, saved.id(), "Spanish"));
        assertFalse(explorer.edit(Kind.PROFILE, conflict.existingId(), "French"));
        assertFalse(explorer.delete(saved.id()));
        assertFalse(open().put(scope, Kind.PROFILE, saved.id(), query));
        assertTrue(explorer.search(Kind.PROFILE, "Italian").hits().isEmpty());
        var reopened = new MemoryExplorer(directory, scope);
        var updated = reopened.search(Kind.PROFILE, "SPANISH").hits().getFirst().record();
        assertEquals(new Profile("language", "Spanish"), updated.content());
        assertEquals(saved.provenance(), updated.provenance());
        assertEquals(saved.createdAt(), updated.createdAt());
        assertEquals(saved.expiresAt(), updated.expiresAt());
        assertTrue(reopened.delete(updated.id()));
        assertTrue(explorer.search(Kind.PROFILE, "Spanish").hits().isEmpty());
    }

    @Test
    void failedOrInterruptedIndexingRollsBackTextAndVectors() throws Exception {
        var store = open();
        store.grantConsent(scope, Consent.ADULT_OPT_IN);
        var saved = store.addIndexed(scope, new Semantic("first"), source, Duration.ofDays(1), query);
        var explorer = new MemoryExplorer(directory, scope);
        assertThrows(IllegalArgumentException.class, () -> explorer.add(new Semantic("incompatible")));
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> explorer.edit(Kind.SEMANTIC, saved.id(), "cancelled"));
        } finally {
            Thread.interrupted();
        }
        assertEquals(List.of(saved), explorer.browse(Kind.SEMANTIC, 10, 0));
        assertEquals(List.of(new Hit(saved, 1)),
                store.retrieve(scope, Kind.SEMANTIC, query, MemoryExplorer.SEARCH).hits());
    }

    @Test
    void childNeedsAnExactParentalGrantAndFictionalTextEvenOnEdit() throws Exception {
        var child = new MemoryScope(scope.profileId(), RoleDefinition.COMIC_CREATOR_COACH,
                scope.projectId(), Audience.CHILD);
        var explorer = new MemoryExplorer(directory, child);
        var fiction = new Semantic("A dragon flies to the moon");
        assertFalse(explorer.enabled());
        assertThrows(IllegalStateException.class, () -> explorer.add(fiction));
        assertThrows(IllegalArgumentException.class, () -> explorer.enable(Consent.ADULT_OPT_IN));
        explorer.enable(Consent.PARENTAL_OPT_IN);
        var saved = explorer.add(fiction);
        String contact = "My email is moon@example.invalid";
        assertThrows(IllegalArgumentException.class, () -> explorer.add(new Episode(contact)));
        assertThrows(IllegalArgumentException.class, () -> explorer.edit(Kind.SEMANTIC, saved.id(), contact));
        assertEquals(saved, explorer.search(Kind.SEMANTIC, "dragon").hits().getFirst().record());
        new MemoryExplorer(directory, child).revoke();
        assertFalse(explorer.enabled());
        assertFalse(explorer.edit(Kind.SEMANTIC, saved.id(), "A blue fox"));
        explorer.enable(Consent.PARENTAL_OPT_IN);
        assertTrue(explorer.search(Kind.SEMANTIC, "dragon").hits().isEmpty());
    }

    @Test
    void findsOneWordInALongNoteAndReportsMatchesOverTheBudget() throws Exception {
        var explorer = new MemoryExplorer(directory, scope);
        explorer.enable(Consent.ADULT_OPT_IN);
        var saved = explorer.add(new Semantic("one two three four five six seven eight nine ten eleven twelve thirteen "
                + "fourteen fifteen sixteen seventeen eighteen nineteen dragon"));
        assertEquals(saved, explorer.search(Kind.SEMANTIC, "dragon").hits().getFirst().record());
        assertEquals(new Results(List.of(), 0), explorer.search(Kind.SEMANTIC, "volcano"));
        explorer.add(new Episode("é".repeat(2049)));
        assertEquals(new Results(List.of(), 1), explorer.search(Kind.EPISODIC, "é".repeat(2049)));
    }

    @Test
    void findsWordsInScriptsWithoutSpaces() {
        var words = new LocalWordEmbedding();
        for (var pair : List.of(List.of("月にドラゴンがいる", "ドラゴン"), List.of("月亮上有一条龙和城堡", "城堡"),
                List.of("มังกรบินไปดวงจันทร์", "ดวงจันทร์"), List.of("Java言語で遊ぶ", "java"), List.of("Java言語で遊ぶ", "言語"))) {
            assertTrue(words.embed(pair.getFirst()).cosine(words.embed(pair.getLast())) > 0, pair.toString());
        }
        assertEquals(0, words.embed("月にドラゴンがいる").cosine(words.embed("城堡")));
    }

    @Test
    void opensASymlinkedDirectory() throws Exception {
        var target = Files.createDirectory(directory.resolve("target"));
        var link = directory.resolve("link");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException unsupported) {
            assumeTrue(false, "Symbolic links are unavailable");
        }
        assertFalse(new MemoryExplorer(link, scope).enabled());
        assertTrue(Files.exists(target.resolve("memory.db")));
    }

    private SqliteMemoryStore open() throws IOException {
        return new SqliteMemoryStore(directory.resolve("memory.db"), Clock.systemUTC());
    }
}
