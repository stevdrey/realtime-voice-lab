package io.github.stevdrey.realtimevoicelab.memory;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Offline lexical baseline for the explorer. Hash collisions are possible, and synonyms are not inferred. */
final class LocalWordEmbedding implements EmbeddingProvider {
    private static final Embedding.Space SPACE = new Embedding.Space("local:word-count-v1", 1024);
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}\\p{M}]+");

    @Override
    public Embedding.Space space() {
        return SPACE;
    }

    @Override
    public Embedding embed(String text) {
        MemoryRecord.validateText(text);
        var normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var words = WORD.matcher(normalized);
        var counts = new float[SPACE.dimensions()];
        while (words.find()) {
            counts[Math.floorMod(words.group().hashCode(), counts.length)]++;
        }
        return new Embedding(SPACE, counts);
    }
}
