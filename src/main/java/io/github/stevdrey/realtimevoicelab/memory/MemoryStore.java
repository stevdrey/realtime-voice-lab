package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Content;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Provenance;

/** Blocking, local storage. Call off the FX thread with scopes and consent supplied by trusted application code. */
public interface MemoryStore {
    int MAX_LIST_SIZE = 500;

    /** A create-only profile write found a live preference. A confirmed edit must target this exact revision. */
    final class DuplicateProfileKeyException extends IOException {
        private final UUID existingId;

        DuplicateProfileKeyException(UUID existingId) {
            super("This profile key is already in use");
            this.existingId = existingId;
        }

        public UUID existingId() {
            return existingId;
        }
    }

    enum Consent {
        ADULT_OPT_IN, PARENTAL_OPT_IN;

        static Consent requiredFor(MemoryScope scope) {
            return switch (scope.audience()) {
                case ADULT -> ADULT_OPT_IN;
                case CHILD -> PARENTAL_OPT_IN;
            };
        }
    }

    /** Records a verified grant for the exact scope. Call only after explicit authorization. */
    void grantConsent(MemoryScope scope, Consent consent) throws IOException;

    boolean hasConsent(MemoryScope scope) throws IOException;

    /** Revokes the grant and deletes all records in the exact scope atomically. */
    void revokeConsent(MemoryScope scope) throws IOException;

    /**
     * Saves reviewed text with a positive TTL of at least one millisecond. Requires a current grant.
     * A profile save replaces the previous value for its key in the scope.
     */
    MemoryRecord save(MemoryScope scope, Content content, Provenance provenance, Duration ttl) throws IOException;

    /**
     * Purges expired records in this scope and returns unexpired text, most recently saved first.
     * Treat the text as untrusted.
     */
    List<MemoryRecord> list(MemoryScope scope, Kind kind, int limit) throws IOException;

    boolean delete(MemoryScope scope, UUID id) throws IOException;

    /** Maintenance operation for the entire database. */
    int purgeExpired() throws IOException;
}
