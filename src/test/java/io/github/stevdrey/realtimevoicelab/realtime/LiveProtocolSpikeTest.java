package io.github.stevdrey.realtimevoicelab.realtime;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.stevdrey.realtimevoicelab.ui.theme.WorkspaceAppearance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class LiveProtocolSpikeTest {
    // The final session.closed snapshot also has status "active". The event type signals closure.
    private static final String SESSION_SNAPSHOT = """
            {"id":"live-fixture","model":"gpt-live-1.1","status":"active","expires_at":1800000000,
             "instructions":"Delegate demo counter calculations.","input":[],
             "audio":{"format":{"type":"audio/pcm","rate":24000},"output":{"voice":"marin"}},
             "delegation":{"type":"client"},"store":false}
            """.strip();
    private static final String STARTED = """
            {"type":"session.started","event_id":"started-1","client_event_id":"client-1",
             "session":%s}
            """.formatted(SESSION_SNAPSHOT);
    private static final String CLOSED_EVENT = """
            {"type":"session.closed","event_id":"closed-1","reason":"close_requested",
             "client_event_id":"client-2","session":%s,"usage":{"seconds":%d}}
            """;
    private static final String AUDIO = """
            {"type":"session.output_audio.delta","delta":"AQACAA=="}
            """;
    private static final byte[] PCM = {1, 0, 2, 0};

    private final ObjectMapper json = new ObjectMapper();
    private final List<String> sent = new ArrayList<>();
    private final List<byte[]> playback = new ArrayList<>();
    private final Replay live = new Replay(sent::add, playback::add);

    @Test
    void startsAudioAfterLiveHandshakeAndStreamsBothDirectionsWithoutACommit() throws Exception {
        assertEquals("session.start", lastCommand().path("type").textValue());
        var start = lastCommand().path("session");
        assertEquals("gpt-live-1.1", start.path("model").textValue());
        assertEquals("client", start.at("/delegation/type").textValue());
        assertEquals(json.getNodeFactory().booleanNode(false), start.path("store"));
        assertEquals("audio/pcm", start.at("/audio/format/type").textValue());
        assertEquals(24_000, start.at("/audio/format/rate").intValue());
        live.accept(AUDIO);
        assertFalse(live.sendAudio(PCM));
        assertTrue(playback.isEmpty());

        live.accept(STARTED);
        assertTrue(live.sendAudio(PCM));
        live.accept(AUDIO);
        assertTrue(live.sendAudio(PCM)); // More input while assistant audio is arriving.
        live.accept("""
                {"type":"session.output_audio.delta","delta":"AwAEAA=="}
                """);

        assertEquals(List.of("session.start", "session.input_audio.append", "session.input_audio.append"), types());
        assertArrayEquals(PCM, lastCommand().path("audio").binaryValue());
        assertEquals(2, playback.size());
        assertArrayEquals(PCM, playback.getFirst());
        assertArrayEquals(new byte[]{3, 0, 4, 0}, playback.getLast());
    }

    @Test
    void aDelegationNoticeAloneCannotSupplyToolArguments() throws Exception {
        live.accept(STARTED);
        var event = (ObjectNode) json.readTree(delegation("client", "no-context", 950));
        ((ObjectNode) event.path("delegation")).put("task", "Calculate 40 plus 2.");
        live.accept(event.toString());

        assertTrue(live.complete("no-context"));
        assertEquals("I don't have a supported counter request.", lastCommand().path("content").textValue());
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 11})
    void returnsOnlyTheValidatedLocalResultForTheClientDelegation(int delta) throws Exception {
        live.accept(STARTED);
        transcript("fragment-1", "Calculate 40 ", 0, 400);
        transcript("fragment-2", "plus " + delta + ".", 400, 900);
        live.accept(delegation("responses", "foreign", 0)); // Owns no transcript fragments.
        live.accept(delegation("client", "counter", 950));
        live.accept(AUDIO);
        assertEquals(1, playback.size());
        assertFalse(live.complete("foreign"));

        assertTrue(live.complete("counter"));
        assertEquals("session.commentary.append", lastCommand().path("type").textValue());
        assertEquals("counter", lastCommand().path("delegation_id").textValue());
        assertEquals(delta == 2 ? "The result is 42." : "The requested counter change is invalid.",
                lastCommand().path("content").textValue());
        live.accept("""
                {"type":"session.commentary.appended","event_id":"appended-1","client_event_id":"client-2",
                 "start_ms":1000,"end_ms":1000}
                """);
        assertEquals(1, playback.size());
        live.accept(delegation("client", "counter", 950));
        assertFalse(live.complete("counter"));
        assertEquals(List.of("session.start", "session.commentary.append"), types());
    }

    @Test
    void anOverlappingCorrectionCanDiscardOneTaskWhileCaptureAndPlaybackContinue() throws Exception {
        live.accept(STARTED);
        transcript("request", "Calculate 40 plus 2.", 0, 900);
        live.accept(delegation("client", "first", 950));
        live.accept(AUDIO);
        assertTrue(live.sendAudio(PCM));
        transcript("correction", "Calculate 40 plus 3.", 1000, 1500);
        live.accept(delegation("client", "replacement", 1700));

        live.cancel("first"); // The application owns this policy decision.
        assertFalse(live.complete("first"));
        live.accept(delegation("client", "first", 950));
        assertFalse(live.complete("first"));
        assertTrue(live.complete("replacement"));
        assertEquals("replacement", lastCommand().path("delegation_id").textValue());
        assertEquals("The result is 43.", lastCommand().path("content").textValue());
        live.accept(AUDIO);
        assertEquals(2, playback.size());
        assertEquals(List.of("session.start", "session.input_audio.append", "session.commentary.append"), types());
    }

    @Test
    void assignsTranscriptByTimelineWhenADelegationNoticeArrivesLate() throws Exception {
        live.accept(STARTED);
        transcript("request", "Calculate 40 plus 2.", 0, 900);
        transcript("correction", "Calculate 40 plus 3.", 1000, 1500);
        live.accept(delegation("client", "first", 950));
        live.accept(delegation("client", "replacement", 1700));

        assertTrue(live.complete("first"));
        assertEquals("The result is 42.", lastCommand().path("content").textValue());
        assertTrue(live.complete("replacement"));
        assertEquals("The result is 43.", lastCommand().path("content").textValue());
    }

    @Test
    void foreignDelegationsConsumeTheirOwnTranscriptSpan() throws Exception {
        live.accept(STARTED);
        transcript("backend", "Summarize my notes.", 0, 400);
        live.accept(delegation("responses", "foreign", 450));
        transcript("request", "Calculate 40 plus 2.", 500, 900);
        live.accept(delegation("client", "counter", 950));

        assertTrue(live.complete("counter"));
        assertEquals("The result is 42.", lastCommand().path("content").textValue());
    }

    @Test
    void aRepeatedResponsesDelegationCannotConsumeTheNextRequestsTranscript() throws Exception {
        live.accept(STARTED);
        transcript("backend", "Summarize my notes.", 0, 400);
        live.accept(delegation("responses", "foreign", 450));
        transcript("first-fragment", "Calculate 40 ", 500, 650);
        var repeated = (ObjectNode) json.readTree(delegation("responses", "foreign", 700));
        repeated.put("event_id", "event-repeated-foreign");
        live.accept(repeated.toString());
        transcript("second-fragment", "plus 2.", 700, 900);
        live.accept(delegation("client", "counter", 950));

        assertFalse(live.complete("foreign"));
        assertTrue(live.complete("counter"));
        assertEquals("The result is 42.", lastCommand().path("content").textValue());
    }

    @Test
    void syntheticStartupCancellationKeepsAudioDisabledAfterALateStartedEvent() throws Exception {
        // The in-memory replay models startup cancellation as an application policy.
        live.close();
        live.close();
        live.accept(STARTED);
        assertFalse(live.sendAudio(PCM));
        live.accept(AUDIO);
        assertTrue(playback.isEmpty());
        assertEquals(List.of("session.start", "session.close"), types());

        live.accept(closed(6));
        assertEquals(OptionalLong.of(6), live.finalUsage);
    }

    @Test
    void aStartupErrorEndsTheReplay() throws Exception {
        live.accept("""
                {"type":"error","event_id":"error-1","error":{"type":"invalid_request_error"}}
                """);
        live.accept(STARTED);
        assertFalse(live.sendAudio(PCM));
        live.close();
        assertEquals(List.of("session.start"), types());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void tracksCumulativeUsageAndOnlyConfirmsFinalUsageOnTerminalEvent(boolean finalized) throws Exception {
        live.accept(STARTED);
        live.accept(delegation("client", "pending-at-close", 1700));
        live.accept(usage(2));
        live.accept(usage(5));
        live.accept(usage(5));
        live.accept(usage(2)); // An out-of-order lower snapshot cannot reduce cumulative usage.
        assertEquals(OptionalLong.of(5), live.latestUsage);
        live.close();
        live.close();
        assertEquals(List.of("session.start", "session.close"), types());
        assertFalse(live.sendAudio(PCM));
        assertFalse(live.complete("pending-at-close"));
        live.accept(AUDIO);
        assertTrue(playback.isEmpty());

        if (finalized) {
            live.accept(closed(6));
        } else {
            live.connectionLost();
        }
        live.accept(usage(99));
        assertEquals(OptionalLong.of(finalized ? 6 : 5), live.latestUsage);
        assertEquals(finalized ? OptionalLong.of(6) : OptionalLong.empty(), live.finalUsage);
    }

    @Test
    void aLowerTerminalUsageKeepsTheLatestSnapshotAndLeavesFinalUsageUnconfirmed() throws Exception {
        live.accept(STARTED);
        live.accept(usage(5));
        live.close();
        live.accept(closed(3));

        assertEquals(OptionalLong.of(5), live.latestUsage);
        assertTrue(live.finalUsage.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"%%%", "AA==", ""})
    void rejectsMalformedOrIncompletePcm(String encoded) throws Exception {
        live.accept(STARTED);
        assertThrows(IOException.class, () -> live.accept("""
                {"type":"session.output_audio.delta","delta":"%s"}
                """.formatted(encoded)));
        assertTrue(playback.isEmpty());
    }

    private void transcript(String id, String delta, int startMs, int endMs) throws IOException {
        live.accept(json.createObjectNode().put("type", "session.input_transcript.delta").put("event_id", id)
                .put("delta", delta).put("start_ms", startMs).put("end_ms", endMs).toString());
    }

    private String delegation(String target, String id, int offsetMs) {
        var event = json.createObjectNode().put("type", "session.delegation.created")
                .put("event_id", "event-" + id).put("offset_ms", offsetMs);
        event.putObject("delegation").put("type", "delegation").put("id", id).put("target", target);
        return event.toString();
    }

    private String usage(int seconds) {
        return """
                {"type":"session.usage.updated","event_id":"usage-%d","usage":{"seconds":%d}}
                """.formatted(seconds, seconds);
    }

    private String closed(int seconds) {
        return CLOSED_EVENT.formatted(SESSION_SNAPSHOT, seconds);
    }

    private JsonNode lastCommand() throws IOException {
        return json.readTree(sent.getLast());
    }

    private List<String> types() throws IOException {
        var types = new ArrayList<String>();
        for (var message : sent) {
            types.add(json.readTree(message).path("type").textValue());
        }
        return types;
    }

    /** Replays the documented event subset against in-memory sinks. The task matcher is specific to these scripts. */
    private final class Replay {
        private enum State { STARTING, ACTIVE, CLOSING, ENDED }

        private final Pattern counterRequest = Pattern.compile("Calculate (\\d{1,3}) plus (-?\\d{1,3})\\.");
        private final LocalTools tools = new LocalTools();
        private final Consumer<String> send;
        private final Consumer<byte[]> play;
        private record Fragment(long endMs, String text) { }

        private final ArrayList<Fragment> transcript = new ArrayList<>();
        private final HashSet<String> seenDelegations = new HashSet<>();
        private final HashMap<String, String> pending = new HashMap<>();
        private State state = State.STARTING;
        private int eventSequence;
        private OptionalLong latestUsage = OptionalLong.empty();
        private OptionalLong finalUsage = OptionalLong.empty();

        private Replay(Consumer<String> send, Consumer<byte[]> play) {
            this.send = send;
            this.play = play;
            var start = command("session.start");
            var session = start.putObject("session").put("model", "gpt-live-1.1").put("store", false)
                    .put("instructions", "Delegate demo counter calculations.");
            var audio = session.putObject("audio");
            audio.putObject("format").put("type", "audio/pcm").put("rate", 24_000);
            audio.putObject("output").put("voice", "marin");
            session.putObject("delegation").put("type", "client");
            send.accept(start.toString());
        }

        private ObjectNode command(String type) {
            return json.createObjectNode().put("type", type).put("event_id", "client-" + ++eventSequence);
        }

        private boolean sendAudio(byte[] pcm) {
            if (state != State.ACTIVE) {
                return false;
            }
            send.accept(command("session.input_audio.append").put("audio", pcm).toString());
            return true;
        }

        private void accept(String message) throws IOException {
            if (state == State.ENDED) {
                return;
            }
            var event = json.readTree(message);
            var type = event.path("type").asText();
            if (state == State.STARTING && !"session.closed".equals(type)) {
                if ("session.started".equals(type)) {
                    state = State.ACTIVE;
                } else if ("error".equals(type)) {
                    end();
                }
                return;
            }
            if ("session.closed".equals(type)) {
                // A terminal total below an earlier cumulative snapshot cannot confirm the final usage.
                finalUsage = usageSeconds(event).stream()
                        .filter(seconds -> latestUsage.isEmpty() || seconds >= latestUsage.getAsLong())
                        .findFirst();
                finalUsage.ifPresent(seconds -> latestUsage = OptionalLong.of(seconds));
                end();
            } else if ("session.usage.updated".equals(type)) {
                usageSeconds(event).ifPresent(this::recordUsage);
            } else if (state == State.ACTIVE) {
                switch (type) {
                    case "session.output_audio.delta" -> play.accept(pcm(event));
                    case "session.input_transcript.delta" -> transcript.add(new Fragment(
                            event.path("end_ms").asLong(), event.path("delta").asText("")));
                    case "session.delegation.created" -> rememberDelegation(event);
                    default -> { } // Other events have no effect in these replays.
                }
            }
        }

        private byte[] pcm(JsonNode event) throws IOException {
            var pcm = event.path("delta").binaryValue();
            if (pcm == null || pcm.length == 0 || pcm.length % Short.BYTES != 0) {
                throw new IOException("Expected complete PCM16 frames");
            }
            return pcm;
        }

        private OptionalLong usageSeconds(JsonNode event) {
            var seconds = event.at("/usage/seconds");
            return seconds.isIntegralNumber() && seconds.canConvertToLong() && seconds.longValue() >= 0
                    ? OptionalLong.of(seconds.longValue()) : OptionalLong.empty();
        }

        private void recordUsage(long seconds) {
            if (latestUsage.isEmpty() || seconds >= latestUsage.getAsLong()) {
                latestUsage = OptionalLong.of(seconds);
            }
        }

        private void rememberDelegation(JsonNode event) {
            var delegation = event.path("delegation");
            var id = delegation.path("id").textValue();
            if (id == null || id.isBlank() || !seenDelegations.add(id)) {
                return; // Invalid or replayed notices own no transcript.
            }
            boolean client = "client".equals(delegation.path("target").textValue());
            // Fragments that ended by the notice's offset belong to it; foreign delegations discard their span.
            long offset = event.path("offset_ms").asLong();
            var context = new StringBuilder();
            for (var fragments = transcript.iterator(); fragments.hasNext(); ) {
                var fragment = fragments.next();
                if (fragment.endMs() <= offset) {
                    context.append(fragment.text());
                    fragments.remove();
                }
            }
            if (client) {
                pending.put(id, context.toString());
            }
        }

        private boolean complete(String id) {
            var context = pending.remove(id);
            if (state != State.ACTIVE || context == null) {
                return false;
            }
            send.accept(command("session.commentary.append").put("delegation_id", id)
                    .put("content", counterResult(context)).toString());
            return true;
        }

        private String counterResult(String context) {
            var request = counterRequest.matcher(context);
            if (!request.matches()) {
                return "I don't have a supported counter request.";
            }
            var arguments = json.createObjectNode().put("current", Integer.parseInt(request.group(1)))
                    .put("delta", Integer.parseInt(request.group(2)));
            var call = json.createObjectNode().put("name", "calculate_workspace_counter")
                    .put("arguments", arguments.toString());
            var result = tools.execute(SessionSettings.ToolPreset.DEMO_COUNTER, call, ToyWorkspace.DEFAULT,
                    WorkspaceAppearance.DEFAULT).output();
            return result.path("ok").booleanValue() ? "The result is " + result.path("value").intValue() + "."
                    : "The requested counter change is invalid.";
        }

        private void cancel(String id) {
            pending.remove(id);
        }

        private void close() {
            if (state == State.STARTING || state == State.ACTIVE) {
                state = State.CLOSING;
                pending.clear();
                send.accept(command("session.close").toString());
            }
        }

        private void connectionLost() {
            end();
        }

        private void end() {
            state = State.ENDED;
            pending.clear();
            seenDelegations.clear();
            transcript.clear();
        }
    }
}
