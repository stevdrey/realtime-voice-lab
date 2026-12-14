package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;

/** Session-owned background work. Never wait on a Future on the FX thread. */
public final class EmbeddingWorker implements AutoCloseable {
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), Thread.ofVirtual().name("memory-embeddings").factory());
    private final EmbeddingProvider provider;
    private final VectorStore store;
    private final Set<Future<?>> pending = new HashSet<>();

    public EmbeddingWorker(EmbeddingProvider provider, VectorStore store) {
        this.provider = Objects.requireNonNull(provider);
        this.store = Objects.requireNonNull(store);
    }

    public Future<Embedding> embed(String approvedText) {
        MemoryRecord.validateText(approvedText);
        return submit(() -> {
            var result = provider.embed(approvedText);
            if (!provider.space().equals(result.space())) {
                throw new IOException("Unexpected embedding space");
            }
            return result;
        });
    }

    public Future<Boolean> put(MemoryScope scope, Kind kind, UUID id, Embedding vector) {
        return submit(() -> store.put(scope, kind, id, vector));
    }

    public Future<List<VectorStore.Match>> search(MemoryScope scope, Kind kind, Embedding query, int k) {
        return submit(() -> store.search(scope, kind, query, k));
    }

    private synchronized <T> Future<T> submit(Callable<T> work) {
        var task = new FutureTask<>(work) {
            @Override
            protected void done() {
                synchronized (EmbeddingWorker.this) {
                    pending.remove(this);
                    executor.remove(this);
                }
            }
        };
        executor.execute(task);
        pending.add(task);
        return task;
    }

    @Override
    public synchronized void close() {
        // Interrupting the active task can free the worker immediately. Detach queued work first.
        // All detached futures are still in pending and must also be cancelled.
        executor.getQueue().clear();
        for (var task : List.copyOf(pending)) {
            task.cancel(true);
        }
        executor.shutdownNow();
    }
}
