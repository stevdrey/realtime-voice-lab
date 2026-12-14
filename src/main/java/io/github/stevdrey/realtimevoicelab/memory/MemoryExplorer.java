package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Content;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Origin;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Profile;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Provenance;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRetrieval.Hit;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRetrieval.Limits;
import io.github.stevdrey.realtimevoicelab.memory.MemoryScope.Audience;
import io.github.stevdrey.realtimevoicelab.memory.MemoryStore.Consent;
import io.github.stevdrey.realtimevoicelab.realtime.StoryProjectPrivacy;

/** Blocking operator actions for a single scope. No conversation, provider or tool access. */
public final class MemoryExplorer {
    public static final List<String> PROFILE_KEYS = List.of("story.style", "story.palette", "language");
    public static final Limits SEARCH = new Limits(10, 0.25, 4096);
    private static final Duration RETENTION = Duration.ofDays(30);

    private final LocalWordEmbedding words = new LocalWordEmbedding();
    private final MemoryScope scope;
    private final SqliteMemoryStore store;

    public MemoryExplorer(Path directory, MemoryScope scope) throws IOException {
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid memory directory");
        }
        this.scope = scope;
        store = new SqliteMemoryStore(directory.resolve("memory.db"), Clock.systemUTC());
    }

    public boolean enabled() throws IOException {
        return store.hasConsent(scope);
    }

    public void enable(Consent consent) throws IOException {
        store.grantConsent(scope, consent);
    }

    public void revoke() throws IOException {
        store.revokeConsent(scope);
    }

    public List<MemoryRecord> browse(Kind kind, int limit, int offset) throws IOException {
        return store.list(scope, kind, limit, offset);
    }

    public List<Hit> search(Kind kind, String query) throws IOException {
        return store.retrieve(scope, kind, words.embed(query), SEARCH);
    }

    public MemoryRecord add(Content content) throws IOException {
        if (content instanceof Profile profile && !PROFILE_KEYS.contains(profile.key())) {
            throw new IllegalArgumentException("Unsupported profile key");
        }
        var vector = reviewedVector(content.text());
        return store.addIndexed(scope, content, new Provenance(Origin.OPERATOR_AUTHORED, UUID.randomUUID()),
                RETENTION, vector);
    }

    public boolean edit(Kind kind, UUID id, String text) throws IOException {
        return store.editIndexed(scope, kind, id, text, reviewedVector(text));
    }

    private Embedding reviewedVector(String text) {
        if (scope.audience() == Audience.CHILD && !StoryProjectPrivacy.acceptsMemory(text)) {
            throw new IllegalArgumentException("Memory requires fictional text");
        }
        return words.embed(text);
    }

    public boolean delete(UUID id) throws IOException {
        return store.delete(scope, id);
    }
}
