package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;

/** Blocking operations on one embedding space per scope and kind. */
public interface VectorStore {
    record Match(UUID id, double cosine) {}

    /** Attach to an existing unexpired record. Returns false if it is no longer eligible. */
    boolean put(MemoryScope scope, Kind kind, UUID id, Embedding vector) throws IOException;

    /** Highest cosine first, ties in ascending canonical UUID text order. */
    List<Match> search(MemoryScope scope, Kind kind, Embedding query, int k) throws IOException;
}
