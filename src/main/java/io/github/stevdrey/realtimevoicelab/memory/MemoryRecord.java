package io.github.stevdrey.realtimevoicelab.memory;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.util.Objects.requireNonNull;

/** An explicitly selected piece of durable text and its local provenance. */
public record MemoryRecord(UUID id, Content content, Provenance provenance, Instant createdAt, Instant expiresAt) {
    private static final int MAX_TEXT_LENGTH = 4096;
    private static final Pattern PROFILE_KEY = Pattern.compile("[a-z][a-z0-9_.-]{0,63}");

    public enum Kind { EPISODIC, SEMANTIC, PROFILE }
    public enum Origin { OPERATOR_AUTHORED, OPERATOR_REVIEWED }

    /** The source reference is an opaque local ID, independent of provider event IDs. */
    public record Provenance(Origin origin, UUID sourceId) {
        public Provenance {
            requireNonNull(origin);
            requireNonNull(sourceId);
        }
    }

    public sealed interface Content permits Episode, Semantic, Profile {
        Kind kind();
        String text();
    }

    public record Episode(String text) implements Content {
        public Episode {
            validateText(text);
        }

        @Override public Kind kind() { return Kind.EPISODIC; }
        @Override public String toString() { return "Episode"; }
    }

    public record Semantic(String text) implements Content {
        public Semantic {
            validateText(text);
        }

        @Override public Kind kind() { return Kind.SEMANTIC; }
        @Override public String toString() { return "Semantic"; }
    }

    public record Profile(String key, String text) implements Content {
        public Profile {
            if (!PROFILE_KEY.matcher(requireNonNull(key)).matches()) {
                throw new IllegalArgumentException("Invalid memory profile key");
            }
            validateText(text);
        }

        @Override public Kind kind() { return Kind.PROFILE; }
        @Override public String toString() { return "Profile"; }
    }

    public MemoryRecord {
        requireNonNull(id);
        requireNonNull(content);
        requireNonNull(provenance);
        requireNonNull(createdAt);
        if (!requireNonNull(expiresAt).isAfter(createdAt)) {
            throw new IllegalArgumentException("Memory expiry must follow creation");
        }
    }

    static void validateText(String text) {
        if (requireNonNull(text).length() > MAX_TEXT_LENGTH || text.isBlank() || text.indexOf(0) >= 0
                || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
            throw new IllegalArgumentException("Invalid memory text");
        }
    }
}
