package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Origin;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Provenance;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Semantic;
import io.github.stevdrey.realtimevoicelab.memory.MemoryScope.Audience;
import io.github.stevdrey.realtimevoicelab.memory.MemoryStore.Consent;
import io.github.stevdrey.realtimevoicelab.realtime.RoleDefinition;

/** Checks JDBC service discovery and the native driver on the application's module path. */
public final class ModularMemoryCheck {
    private ModularMemoryCheck() {}

    public static void main(String[] args) throws Exception {
        var directory = Files.createTempDirectory("rvl-memory-module-");
        var file = directory.resolve("memory.sqlite");
        try {
            var clock = Clock.systemUTC();
            var scope = new MemoryScope(UUID.randomUUID(), RoleDefinition.ENGLISH_COACH, Optional.empty(), Audience.ADULT);
            var store = new SqliteMemoryStore(file, clock);
            store.grantConsent(scope, Consent.ADULT_OPT_IN);
            var saved = store.save(scope, new Semantic("The paper fox lights the lantern"),
                    new Provenance(Origin.OPERATOR_AUTHORED, UUID.randomUUID()), Duration.ofMinutes(1));
            var vector = new EmbeddingProvider.Fake(8).embed(saved.content().text());
            if (!store.put(scope, Kind.SEMANTIC, saved.id(), vector)) {
                throw new AssertionError("Failed to attach a synthetic embedding");
            }
            var reopened = new SqliteMemoryStore(file, clock);
            if (!reopened.search(scope, Kind.SEMANTIC, vector, 1).getFirst().id().equals(saved.id())) {
                throw new AssertionError("Failed to find the saved vector on the module path");
            }
            if (!reopened.list(scope, Kind.SEMANTIC, 1).equals(List.of(saved))) {
                throw new AssertionError("The application module must reopen and read a saved memory");
            }
        } finally {
            // Best-effort cleanup must not replace the original failure.
            try (var leftovers = Files.list(directory)) {
                for (var leftover : leftovers.toList()) {
                    Files.deleteIfExists(leftover);
                }
                Files.deleteIfExists(directory);
            } catch (IOException cleanup) {
                System.err.println("Could not remove the temporary memory check directory");
            }
        }
    }
}
