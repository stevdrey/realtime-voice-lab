package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodySubscribers;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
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
            assertEquals("Embedding response was invalid and may have been billed", failure.getMessage());
        }
        var rejected = new OpenAiEmbeddingProvider(MODEL, 2, request -> reply(429, RESPONSE));
        assertFailure("Embedding request failed with HTTP status 429", rejected);
        assertFailure("Embedding request timed out", new OpenAiEmbeddingProvider(MODEL, 2, request -> {
            throw new HttpTimeoutException("marker");
        }));
        assertFailure("Embedding request failed before a complete response was received",
                new OpenAiEmbeddingProvider(MODEL, 2, request -> {
                    throw new IOException("marker");
                }));
    }

    @Test
    void sendsAuthorizedRequestsOverHttpAndBoundsTheResponse() throws Exception {
        var requests = new AtomicInteger();
        var authorization = new AtomicReference<String>();
        var body = new AtomicReference<String>();
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/stalled")) {
                    release.await();
                }
                // Trailing whitespace keeps the JSON valid, so only the byte limit can reject it.
                var bytes = (path.equals("/large") ? RESPONSE + " ".repeat(256 * 1024) : RESPONSE)
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var origin = origin(server);
            assertArrayEquals(new float[]{1, -2}, decode(redirected(origin + "/ok", "synthetic-key", null).embed("moon")));
            assertEquals("Bearer synthetic-key", authorization.get());
            assertEquals("moon", new ObjectMapper().readTree(body.get()).path("input").textValue());
            assertFailure("Embedding request failed before a complete response was received",
                    redirected(origin + "/large", "synthetic-key", null));
            assertEquals(2, requests.get());
            for (String missing : new String[]{null, " "}) {
                assertFailure("OPENAI_API_KEY is not configured", redirected(origin + "/ok", missing, null));
            }
            assertEquals(2, requests.get());
            assertFailure("Embedding request timed out",
                    redirected(origin + "/stalled", "synthetic-key", Duration.ofMillis(300)));
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void timesOutWhileReadingAPartialResponseBody() throws Exception {
        var partialSent = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var handlerExited = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/partial", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                var bytes = RESPONSE.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                var output = exchange.getResponseBody();
                output.write(bytes, 0, bytes.length / 2);
                output.flush();
                partialSent.countDown();
                release.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } finally {
                handlerExited.countDown();
            }
        });
        var provider = redirected(origin(server) + "/partial", "synthetic-key", Duration.ofSeconds(1));
        var request = new FutureTask<Void>(() -> {
            assertFailure("Embedding request timed out", provider);
            return null;
        });
        server.start();
        var caller = Thread.startVirtualThread(request);
        try {
            assertTrue(partialSent.await(3, TimeUnit.SECONDS), "Server did not flush the partial response");
            // The provider must finish while the server is still withholding the rest of the body.
            request.get(4, TimeUnit.SECONDS);
            assertEquals(1, handlerExited.getCount(), "Server closed the response before the timeout");
        } finally {
            request.cancel(true);
            release.countDown();
            server.stop(0);
        }
        assertTrue(caller.join(Duration.ofSeconds(3)), "Embedding caller did not exit");
        assertTrue(handlerExited.await(3, TimeUnit.SECONDS), "HTTP handler did not exit");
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

    private URI origin(HttpServer server) throws URISyntaxException {
        var address = server.getAddress();
        return new URI("http", null, address.getAddress().getHostAddress(), address.getPort(), null, null, null);
    }

    /** Points the provider's own request at the local server. */
    private OpenAiEmbeddingProvider redirected(String uri, String key, Duration timeout) {
        return new OpenAiEmbeddingProvider(MODEL, 2, request -> {
            assertEquals(Duration.ofSeconds(15), request.timeout().orElseThrow());
            var local = HttpRequest.newBuilder(request, (name, value) -> true).uri(URI.create(uri));
            if (timeout != null) {
                local.timeout(timeout);
            }
            return OpenAiEmbeddingProvider.send(local.build(), key);
        });
    }

    private void assertFailure(String message, OpenAiEmbeddingProvider provider) {
        var failure = assertThrows(IOException.class, () -> provider.embed("moon"));
        assertEquals(message, failure.getMessage());
        assertNull(failure.getCause());
    }

    private float[] decode(Embedding vector) {
        var values = new float[vector.space().dimensions()];
        ByteBuffer.wrap(vector.encode()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(values);
        return values;
    }

    private OpenAiEmbeddingProvider.Reply reply(int status, String body) {
        return new OpenAiEmbeddingProvider.Reply(status, body.getBytes(StandardCharsets.UTF_8));
    }
}
