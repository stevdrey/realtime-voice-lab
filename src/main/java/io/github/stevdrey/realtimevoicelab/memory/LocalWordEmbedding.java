package io.github.stevdrey.realtimevoicelab.memory;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Offline lexical baseline for the explorer. Hash collisions are possible, and synonyms are not inferred. */
final class LocalWordEmbedding implements EmbeddingProvider {
    private static final Embedding.Space SPACE = new Embedding.Space("local:word-count-v1", 1024);
    // These scripts do not separate words with spaces. The long vowel mark has no script of its own.
    private static final String UNSPACED = "\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\u30FC"
            + "\\p{IsThai}\\p{IsLao}\\p{IsKhmer}\\p{IsMyanmar}";
    private static final Pattern WORD = Pattern.compile(
            "(?<unspaced>[" + UNSPACED + "]+)|[\\p{L}\\p{N}\\p{M}&&[^" + UNSPACED + "]]+");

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
            if (words.group("unspaced") == null) {
                count(counts, words.group());
            } else {
                countPairs(counts, words.group());
            }
        }
        return new Embedding(SPACE, counts);
    }

    /** Overlapping character pairs let a query match inside a run. A lone character stays whole. */
    private void countPairs(float[] counts, String run) {
        var points = run.codePoints().toArray();
        if (points.length == 1) {
            count(counts, run);
        }
        for (int i = 0; i + 1 < points.length; i++) {
            count(counts, new String(points, i, 2));
        }
    }

    private void count(float[] counts, String word) {
        counts[Math.floorMod(word.hashCode(), counts.length)]++;
    }
}
