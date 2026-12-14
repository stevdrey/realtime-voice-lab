package io.github.stevdrey.realtimevoicelab.memory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

import io.github.stevdrey.realtimevoicelab.memory.Embedding.Space;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Explicit paid integration. Never selected by the desktop application. */
public final class OpenAiEmbeddingProvider implements EmbeddingProvider {
    private static final URI ENDPOINT = URI.create("https://api.openai.com/v1/embeddings");
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    record Reply(int status, byte[] body) {}

    @FunctionalInterface
    interface Transport {
        Reply post(HttpRequest request) throws IOException, InterruptedException;
    }

    /** Carries a fixed message that is safe to show. */
    private static final class ProviderException extends IOException {
        ProviderException(String message) {
            super(message);
        }
    }

    private final String model;
    private final Space space;
    private final Transport transport;

    public OpenAiEmbeddingProvider(String model, int dimensions) {
        this(model, dimensions, request -> send(request, System.getenv("OPENAI_API_KEY")));
    }

    OpenAiEmbeddingProvider(String model, int dimensions, Transport transport) {
        int maximum = switch (model) {
            case "text-embedding-3-small" -> 1536;
            case "text-embedding-3-large" -> 3072;
            default -> throw new IllegalArgumentException("Unsupported embedding model");
        };
        if (dimensions > maximum) {
            throw new IllegalArgumentException("Unsupported embedding dimensions");
        }
        this.model = model;
        this.space = new Space("openai:" + model, dimensions);
        this.transport = transport;
    }

    @Override
    public Space space() {
        return space;
    }

    @Override
    public Embedding embed(String text) throws IOException, InterruptedException {
        MemoryRecord.validateText(text);
        boolean received = false;
        try {
            var body = JSON.createObjectNode().put("model", model).put("dimensions", space.dimensions())
                    .put("encoding_format", "float").put("input", text);
            var request = HttpRequest.newBuilder(ENDPOINT).timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))).build();
            var reply = transport.post(request);
            if (reply.status() != 200) {
                throw new ProviderException("Embedding request failed with HTTP status " + reply.status());
            }
            received = true;
            var response = JSON.readTree(reply.body());
            var data = response.path("data");
            var item = data.path(0);
            var coordinates = item.path("embedding");
            if (!model.equals(response.path("model").textValue())
                    || !"list".equals(response.path("object").textValue())
                    || !data.isArray() || data.size() != 1 || !"embedding".equals(item.path("object").textValue())
                    || !item.path("index").isInt() || item.path("index").intValue() != 0
                    || !coordinates.isArray() || coordinates.size() != space.dimensions()) {
                throw new IOException();
            }
            float[] values = new float[coordinates.size()];
            for (int i = 0; i < values.length; i++) {
                var number = coordinates.get(i);
                if (!number.isNumber()) {
                    throw new IOException();
                }
                values[i] = number.floatValue();
            }
            return new Embedding(space, values);
        } catch (ProviderException failure) {
            throw failure;
        } catch (HttpTimeoutException timeout) {
            throw new IOException("Embedding request timed out");
        } catch (IOException | RuntimeException failure) {
            // Transport, JSON and header errors can contain sensitive input.
            throw new IOException(received ? "Embedding response was invalid and may have been billed"
                    : "Embedding request failed before a complete response was received");
        }
    }

    static Reply send(HttpRequest request, String key) throws IOException, InterruptedException {
        if (key == null || key.isBlank()) {
            throw new ProviderException("OPENAI_API_KEY is not configured");
        }
        var authorized = HttpRequest.newBuilder(request, (name, value) -> true)
                .header("Authorization", "Bearer " + key).build();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var response = client.send(authorized, BodyHandlers.limiting(BodyHandlers.ofByteArray(), 256 * 1024));
            return new Reply(response.statusCode(), response.body());
        }
    }
}
