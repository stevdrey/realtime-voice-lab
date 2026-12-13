package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Random;

/** Blocking single-text operation. Only submit text separately approved for this provider. */
public interface EmbeddingProvider {
    Embedding.Space space();

    Embedding embed(String text) throws IOException, InterruptedException;

    /** Repeatable synthetic vectors for offline exercises. No semantic meaning. */
    record Fake(int dimensions) implements EmbeddingProvider {
        public Fake {
            new Embedding.Space("fake:v1", dimensions);
        }

        @Override
        public Embedding.Space space() {
            return new Embedding.Space("fake:v1", dimensions);
        }

        @Override
        public Embedding embed(String text) {
            MemoryRecord.validateText(text);
            long seed = 0;
            for (byte value : text.getBytes(StandardCharsets.UTF_8)) {
                seed = 257 * seed + value;
            }
            var random = new Random(seed);
            var values = new float[dimensions];
            for (int i = 0; i < dimensions; i++) {
                values[i] = random.nextBoolean() ? 1 : -1;
            }
            return new Embedding(space(), values);
        }
    }
}
