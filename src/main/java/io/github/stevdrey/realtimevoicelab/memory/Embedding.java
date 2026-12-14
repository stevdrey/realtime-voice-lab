package io.github.stevdrey.realtimevoicelab.memory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static java.util.Objects.requireNonNull;

/** Immutable Float32 vector. Model IDs include the provider namespace. */
public final class Embedding {
    public record Space(String model, int dimensions) {
        public Space {
            if (!model.matches("[a-zA-Z0-9._:/-]{1,128}") || dimensions < 1 || dimensions > 4096) {
                throw new IllegalArgumentException("Invalid embedding space");
            }
        }
    }

    private final Space space;
    private final float[] values;
    private final double norm;

    public Embedding(Space space, float... values) {
        this.space = requireNonNull(space);
        if (values.length != space.dimensions()) {
            throw new IllegalArgumentException("Wrong embedding dimensions");
        }
        this.values = values.clone();
        double squared = dot(this.values);
        if (!Double.isFinite(squared) || squared == 0) {
            throw new IllegalArgumentException("Invalid embedding coordinates");
        }
        norm = Math.sqrt(squared);
    }

    public Space space() {
        return space;
    }

    public double cosine(Embedding other) {
        if (!space.equals(other.space)) {
            throw new IllegalArgumentException("Incompatible embedding spaces");
        }
        return Math.clamp(dot(other.values) / (norm * other.norm), -1.0, 1.0);
    }

    private double dot(float[] other) {
        double sum = 0;
        for (int i = 0; i < values.length; i++) {
            sum += (double) values[i] * other[i];
        }
        return sum;
    }

    byte[] encode() {
        var buffer = ByteBuffer.allocate(values.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        buffer.asFloatBuffer().put(values);
        return buffer.array();
    }

    static Embedding decode(Space space, byte[] bytes) {
        if (bytes == null || bytes.length != space.dimensions() * Float.BYTES) {
            throw new IllegalArgumentException("Invalid embedding size");
        }
        var values = new float[space.dimensions()];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(values);
        return new Embedding(space, values);
    }
}
