package io.github.stevdrey.realtimevoicelab.realtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtLoggingLevel;
import ai.onnxruntime.OrtSession;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Executes the pinned Laya multilingual v1 ONNX export with the same prompt as the offline pilot. */
final class LayaClassifier implements ComicPrivacy.Judge, AutoCloseable {
    private static final String WEIGHTS = "laya-multilingual.int8.onnx";
    private static final String TOKENIZER = "tokenizer.json";
    private static final String MODEL_DIGEST = "e02282f97e5dd4fe41376af6c0afb2a317fc444a25fec2db1fdbcece346d5c27";
    private static final String TOKENIZER_DIGEST = "609d8f4c067cd3950f88594c5a802616cea245823836ef5848ee4fc40aab5b6f";
    // Values from laya_config.json and the vocabulary of the pinned tokenizer.
    private static final int HEAD_BUDGET = 256;
    private static final int SEQUENCE_BUDGET = 1024;
    private static final int OPTION_BUDGET = 48;
    private static final long BOS = 2;
    private static final long SEP = 1;
    private static final long MASK = 4;
    private static final Prompt EN = new Prompt(
            "In this story submission, whom does the author attribute the highlighted detail to?",
            List.of(" fiction: The detail belongs to a character or fictional place, or is ordinary story action.",
                    " personal: The author attributes this identifying or contact detail to themself or a real person.",
                    " uncertain: The detail could identify someone but the words do not establish whom it belongs to."));
    private static final Prompt ES = new Prompt(
            "En esta respuesta para un cuento, ¿a quién atribuye el autor el detalle destacado?",
            List.of(" fiction: El detalle pertenece a un personaje o lugar ficticio, o es una acción narrativa.",
                    " personal: El autor atribuye el dato que identifica o permite contactar a sí mismo o a una persona real.",
                    " uncertain: El dato podría identificar a alguien y el texto no aclara a quién pertenece."));

    private final ObjectMapper json = new ObjectMapper();
    private final OrtEnvironment environment;
    private final HuggingFaceTokenizer tokenizer;
    private final OrtSession session;
    private OrtSession.RunOptions running;

    LayaClassifier(Path bundle) throws IOException, OrtException {
        var weights = bundle.resolve(WEIGHTS);
        var tokenizerFile = bundle.resolve(TOKENIZER);
        verifyFile(weights, MODEL_DIGEST);
        verifyFile(tokenizerFile, TOKENIZER_DIGEST);
        environment = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR);
        environment.setTelemetry(false);
        tokenizer = HuggingFaceTokenizer.newInstance(tokenizerFile);
        try (var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(4);
            options.setInterOpNumThreads(1);
            session = environment.createSession(weights.toString(), options);
        } catch (OrtException | RuntimeException | LinkageError error) {
            tokenizer.close();
            throw error;
        }
    }

    @Override
    public ComicPrivacy.Scores decide(ComicPrivacy.Input input, String detail)
            throws IOException, OrtException, InterruptedException {
        var prompt = input.language() == ComicPrivacy.Language.ES ? ES : EN;
        var ids = new ArrayList<Long>();
        ids.add(BOS);
        append(ids, tokenize("choice question: " + prompt.question()), HEAD_BUDGET);
        ids.add(SEP);
        var markers = new long[prompt.options().size()];
        for (int i = 0; i < markers.length; i++) {
            markers[i] = ids.size();
            ids.add(MASK);
            append(ids, tokenize(prompt.options().get(i)), OPTION_BUDGET);
        }
        if (ids.size() - 2 > HEAD_BUDGET) {
            throw new IOException("Laya prompt exceeds the question budget");
        }
        ids.add(SEP);
        var state = tokenize(stateJson(input, detail));
        if (ids.size() + state.length + 1 > SEQUENCE_BUDGET) {
            throw new IOException("Laya input exceeds the sequence budget");
        }
        append(ids, state, SEQUENCE_BUDGET);
        ids.add(SEP);
        var tokens = new long[ids.size()];
        for (int i = 0; i < tokens.length; i++) {
            tokens[i] = ids.get(i);
        }
        return infer(tokens, markers);
    }

    private ComicPrivacy.Scores infer(long[] tokens, long[] markers) throws OrtException, InterruptedException {
        var attention = new long[tokens.length];
        Arrays.fill(attention, 1L);
        var mask = new boolean[markers.length];
        Arrays.fill(mask, true);
        try (var ids = OnnxTensor.createTensor(environment, new long[][] {tokens});
             var attentionMask = OnnxTensor.createTensor(environment, new long[][] {attention});
             var markerPositions = OnnxTensor.createTensor(environment, new long[][] {markers});
             var markerMask = OnnxTensor.createTensor(environment, new boolean[][] {mask});
             var type = OnnxTensor.createTensor(environment, new long[] {0});
             var options = new OrtSession.RunOptions()) {
            synchronized (this) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException();
                }
                running = options;
            }
            try (var result = session.run(Map.of("input_ids", ids, "attention_mask", attentionMask,
                    "marker_pos", markerPositions, "marker_mask", markerMask, "qtype", type), options)) {
                var logits = ((float[][]) result.get("logits").orElseThrow().getValue())[0];
                if (logits.length != markers.length) {
                    throw new IllegalArgumentException("Unexpected model output");
                }
                double peak = Math.max(logits[0], Math.max(logits[1], logits[2]));
                double fiction = Math.exp(logits[0] - peak);
                double personal = Math.exp(logits[1] - peak);
                double uncertain = Math.exp(logits[2] - peak);
                double sum = fiction + personal + uncertain;
                return new ComicPrivacy.Scores(fiction / sum, personal / sum, uncertain / sum);
            } finally {
                synchronized (this) {
                    running = null;
                }
            }
        }
    }

    synchronized void cancelInference() {
        if (running != null) {
            try {
                running.setTerminate(true);
            } catch (OrtException ignored) {
                // The session will discard the result even if the native call cannot be interrupted.
            }
        }
    }

    private long[] tokenize(String text) {
        return tokenizer.encode(text, false, false).getIds();
    }

    private void append(ArrayList<Long> output, long[] tokens, int limit) {
        for (int i = 0; i < Math.min(tokens.length, limit); i++) {
            output.add(tokens[i]);
        }
    }

    private String stateJson(ComicPrivacy.Input input, String detail) throws JsonProcessingException {
        var turns = new StringJoiner(", ", "[", "]");
        for (var turn : input.history()) {
            var object = new StringJoiner(", ", "{", "}")
                    .add("\"role\": " + json.writeValueAsString(turn.role()))
                    .add("\"text\": " + json.writeValueAsString(turn.text()));
            if (turn.referent() != null) {
                String label = turn.referent() == ComicPrivacy.Label.UNCERTAIN
                        ? "ambiguous" : turn.referent().name().toLowerCase(Locale.ROOT);
                object.add("\"referent\": " + json.writeValueAsString(label));
                if (turn.kind() != null) {
                    object.add("\"detail_type\": " + json.writeValueAsString(turn.kind().name().toLowerCase(Locale.ROOT)));
                }
            }
            turns.add(object.toString());
        }
        return "{\"previous_turns\": " + turns + ", \"text\": " + json.writeValueAsString(input.text())
                + ", \"highlighted_detail\": " + json.writeValueAsString(detail) + "}";
    }

    private void verifyFile(Path file, String expected) throws IOException {
        try (var input = Files.newInputStream(file)) {
            var digest = MessageDigest.getInstance("SHA-256");
            var buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("Model verification cancelled");
                }
                digest.update(buffer, 0, count);
            }
            if (!HexFormat.of().formatHex(digest.digest()).equals(expected)) {
                throw new IOException("Laya model bundle failed verification");
            }
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override
    public void close() {
        try {
            session.close();
        } catch (OrtException ignored) {
            // Nothing from an inference or its input is reported to the workspace or logs.
        } finally {
            tokenizer.close();
        }
    }

    private record Prompt(String question, List<String> options) {}
}
