package io.github.stevdrey.realtimevoicelab.memory;

import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

import static java.util.Objects.requireNonNull;

/** In-memory text for one session. The session owner closes it when its scope or session ends. */
public final class WorkingMemory implements AutoCloseable {
    public enum Speaker { USER, ASSISTANT }

    public record Turn(Speaker speaker, String text) {
        public Turn {
            requireNonNull(speaker);
            MemoryRecord.validateText(text);
        }

        @Override
        public String toString() {
            return "Turn[" + speaker + "]";
        }
    }

    private final MemoryScope scope;
    private final UUID sessionId;
    private final int capacity;
    private final ArrayDeque<Turn> turns = new ArrayDeque<>();
    private boolean closed;

    public WorkingMemory(MemoryScope scope, UUID sessionId, int capacity) {
        this.scope = requireNonNull(scope);
        this.sessionId = requireNonNull(sessionId);
        if (capacity < 1) {
            throw new IllegalArgumentException("Working memory needs positive capacity");
        }
        this.capacity = capacity;
    }

    public MemoryScope scope() {
        return scope;
    }

    public UUID sessionId() {
        return sessionId;
    }

    public synchronized void append(Turn turn) {
        if (closed) {
            throw new IllegalStateException("Working memory is closed");
        }
        requireNonNull(turn);
        if (turns.size() == capacity) {
            turns.removeFirst();
        }
        turns.addLast(turn);
    }

    public synchronized List<Turn> snapshot() {
        return List.copyOf(turns);
    }

    @Override
    public synchronized void close() {
        closed = true;
        turns.clear();
    }
}
