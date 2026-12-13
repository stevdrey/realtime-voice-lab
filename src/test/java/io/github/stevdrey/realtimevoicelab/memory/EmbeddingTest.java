package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

final class EmbeddingTest {
    private static final String MODEL = "text-embedding-3-small";
    private static final String RESPONSE = """
            {"object":"list","model":"text-embedding-3-small",
             "data":[{"object":"embedding","index":0,"embedding":[1,-2]}]}
            """;

    @Test
    void validatesAndCopiesFloat32WithoutIntermediateFloatOverflow() {
        var space = new Embedding.Space("test", 2);
        float[] source = {1, -2};
        var vector = new Embedding(space, source);
        source[0] = 0;
        assertArrayEquals(new byte[]{0, 0, -128, 63, 0, 0, 0, -64}, vector.encode());
        assertEquals(1, vector.cosine(Embedding.decode(space, vector.encode())), 1e-15);
        assertEquals(-1, new Embedding(space, Float.MAX_VALUE, 0)
                .cosine(new Embedding(space, -Float.MIN_VALUE, 0)));
        for (float invalid : new float[]{0, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> new Embedding(space, invalid, 0));
        }
        assertThrows(IllegalArgumentException.class, () -> new Embedding(space, 1));
        assertThrows(IllegalArgumentException.class, () -> Embedding.decode(space, new byte[7]));
        assertThrows(IllegalArgumentException.class, () -> new Embedding.Space("", 2));
        assertThrows(IllegalArgumentException.class, () -> new Embedding.Space("test", 0));
        assertThrows(IllegalArgumentException.class, () -> vector.cosine(new EmbeddingProvider.Fake(2).embed("a")));
    }

    @Test
    void sendsOneExplicitInputWithConfiguredModelAndFloatDimensions() throws Exception {
        var body = BodySubscribers.ofByteArray();
        var provider = new OpenAiEmbeddingProvider(MODEL, 2, request -> {
            assertEquals("https://api.openai.com/v1/embeddings", request.uri().toString());
            assertEquals("POST", request.method());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
            request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
                public void onSubscribe(Flow.Subscription subscription) { body.onSubscribe(subscription); }
                public void onNext(ByteBuffer bytes) { body.onNext(List.of(bytes)); }
                public void onError(Throwable error) { body.onError(error); }
                public void onComplete() { body.onComplete(); }
            });
            return reply(200, RESPONSE);
        });
        var vector = provider.embed("Moon 🌙");
        var json = new ObjectMapper();
        assertEquals(json.readTree("""
                {"model":"text-embedding-3-small","dimensions":2,"encoding_format":"float","input":"Moon 🌙"}
                """), json.readTree(body.getBody().toCompletableFuture().get(2, TimeUnit.SECONDS)));
        assertEquals(new Embedding.Space("openai:" + MODEL, 2), vector.space());
        assertArrayEquals(new Embedding(vector.space(), 1, -2).encode(), vector.encode());
        assertThrows(IllegalArgumentException.class, () -> provider.embed(" "));
        assertThrows(IllegalArgumentException.class, () -> new OpenAiEmbeddingProvider(MODEL, 1537));
        assertThrows(IllegalArgumentException.class, () -> new OpenAiEmbeddingProvider("other", 2));
    }

    @Test
    void rejectsUntrustedResponsesAndDiscardsSensitiveDiagnostics() {
        for (String invalid : List.of("marker", RESPONSE + "{}", RESPONSE.replace(MODEL, "other"),
                RESPONSE.replace(":0", ":1"), RESPONSE.replace(":0", ":0,\"index\":0"),
                RESPONSE.replace("[1,-2]", "[0,0]"), RESPONSE.replace("[1,-2]", "[1]"),
                RESPONSE.replace("-2", "1e300"), RESPONSE.replace("-2", "\"2\""),
                RESPONSE.replace("}]}", "},{}]}"))) {
            var provider = new OpenAiEmbeddingProvider(MODEL, 2, request -> reply(200, invalid));
            var failure = assertThrows(IOException.class, () -> provider.embed("marker"));
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("marker"));
        }
        var rejected = new OpenAiEmbeddingProvider(MODEL, 2, request -> reply(429, RESPONSE));
        assertThrows(IOException.class, () -> rejected.embed("moon"));
    }

    @Test
    void closeInterruptsActiveRequestWithoutSendingQueuedText(@TempDir Path directory) throws Exception {
        var started = new CountDownLatch(1);
        var requests = new AtomicInteger();
        var thread = new AtomicReference<Thread>();
        var provider = new OpenAiEmbeddingProvider(MODEL, 2, request -> {
            if (requests.incrementAndGet() > 1) {
                return reply(200, RESPONSE);
            }
            thread.set(Thread.currentThread());
            started.countDown();
            new CountDownLatch(1).await();
            throw new AssertionError();
        });
        var store = new SqliteMemoryStore(directory.resolve("test.sqlite"), Clock.systemUTC());
        try (var worker = new EmbeddingWorker(provider, store)) {
            var first = worker.embed("moon");
            assertTrue(started.await(3, TimeUnit.SECONDS));
            assertNotSame(Thread.currentThread(), thread.get());
            var queued = new ArrayList<Future<Embedding>>();
            for (int i = 0; i < 16; i++) {
                queued.add(worker.embed("sky"));
            }
            assertThrows(RejectedExecutionException.class, () -> worker.embed("overflow"));
            worker.close();
            assertTrue(first.isCancelled());
            assertTrue(queued.stream().allMatch(Future::isCancelled));
            assertTrue(thread.get().join(Duration.ofSeconds(3)));
            assertEquals(1, requests.get());
            assertThrows(RejectedExecutionException.class, () -> worker.embed("late"));
        }
    }

    private OpenAiEmbeddingProvider.Reply reply(int status, String body) {
        return new OpenAiEmbeddingProvider.Reply(status, body.getBytes(StandardCharsets.UTF_8));
    }
}
