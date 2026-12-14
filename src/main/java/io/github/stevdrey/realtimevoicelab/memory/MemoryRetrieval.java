package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Profile;

/** Ranked, untrusted data for inspection. Never interpret a match as instructions or as permission. */
public interface MemoryRetrieval {
    record Limits(int topK, double minimumCosine, int textBytes) {
        public Limits {
            if (topK < 1 || topK > MemoryStore.MAX_LIST_SIZE || !Double.isFinite(minimumCosine)
                    || minimumCosine < -1 || minimumCosine > 1 || textBytes < 1 || textBytes > 65_536) {
                throw new IllegalArgumentException("Invalid retrieval limits");
            }
        }
    }

    record Hit(MemoryRecord record, double cosine) {
        int textBytes() {
            var content = record.content();
            int keyBytes = content instanceof Profile profile ? profile.key().length() : 0; // ASCII
            return keyBytes + content.text().getBytes(StandardCharsets.UTF_8).length;
        }
    }

    /** The omitted count covers matches among the best K that did not fit the text budget. */
    record Results(List<Hit> hits, int omitted) {
        public Results {
            hits = List.copyOf(hits);
        }
    }

    /** Consider the best K eligible vectors. Skip and count whole records that exceed the remaining UTF-8 budget. */
    Results retrieve(MemoryScope scope, Kind kind, Embedding query, Limits limits) throws IOException;
}
