package io.github.stevdrey.realtimevoicelab.realtime;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.stevdrey.realtimevoicelab.audio.FakeMicrophone;
import io.github.stevdrey.realtimevoicelab.audio.FakeSpeaker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class EventInspectorTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void evictsOldestEntriesAndKeepsImmutableChronologicalSnapshots() {
        var now = Instant.parse("2026-01-02T03:04:05.678Z");
        var inspector = new EventInspector(Clock.fixed(now, ZoneOffset.UTC));
        for (int index = 0; index < EventInspector.CAPACITY; index++) {
            inspector.incoming("rate_limits.updated", null, null);
        }
        var original = inspector.snapshot();
        inspector.outgoing("response.cancel", null, null);
        var current = inspector.snapshot();

        assertEquals(EventInspector.CAPACITY, current.size());
        assertEquals(original.subList(1, original.size()), current.subList(0, current.size() - 1));
        assertEquals(now, current.getLast().timestamp());
        assertEquals("response.cancel", current.getLast().type());
        assertSame(current, inspector.snapshot());
        assertThrows(UnsupportedOperationException.class, current::clear);
        inspector.clear();
        assertTrue(inspector.snapshot().isEmpty());
        assertEquals(EventInspector.CAPACITY, current.size());
    }

    @Test
    void capturesOnlySafeMetadataFromBothDirectionsAfterFrameAssembly() throws Exception {
        var transport = new FakeTransport();
        var session = new RealtimeSession(transport, () -> {});
        try (session) {
            session.connect(RealtimeSession.DEFAULT_MODEL);
            var socket = transport.attempts.getFirst();
            socket.ready();
            assertEquals(List.of("session.created", "session.update", "session.updated"),
                    session.inspectedEvents().stream().map(EventInspector.Entry::type).toList());
            assertFalse(session.inspectedEvents().get(1).jsonDetail().contains("Respond briefly"));

            socket.text("""
                    {"event_id":"synthetic-private-id","type":"new.private.event",
                     "nested":{"authorization":"Bearer synthetic-secret","audio":"c2VjcmV0",
                    """, false);
            assertEquals(3, session.inspectedEvents().size());
            socket.text("\"transcript\":\"synthetic-personal-text\"}}", true);
            var unknown = session.inspectedEvents().getLast();
            assertEquals("Unknown event", unknown.type());
            assertTrue(unknown.eventId().matches("server-[0-9a-f]{24}"));
            assertEquals(RealtimeSession.State.READY, session.status().state());

            // The delta may precede the type. Its byte count is of the decoded audio.
            socket.text("""
                    {"delta":"AQIDBA==","type":"response.output_audio.delta",
                     "event_id":"synthetic-private-id","response_id":"synthetic-private-response"}
                    """, true);
            var audio = session.inspectedEvents().getLast();
            var audioJson = json.readTree(audio.jsonDetail());
            assertEquals(4, audioJson.path("audio_bytes").intValue());
            assertEquals("incoming", audioJson.path("direction").textValue());
            assertEquals(unknown.eventId(), audioJson.path("event_id").textValue());
            assertEquals(5, audioJson.size());

            assertTrue(session.sendText("synthetic-user-message"));
            var item = session.inspectedEvents().getLast();
            assertEquals(EventInspector.Direction.OUTGOING, item.direction());
            assertEquals("conversation.item.create", item.type());
            assertEquals(json.readTree(socket.writes.getLast()).path("event_id").textValue(), item.eventId());
            assertEquals(4, json.readTree(item.jsonDetail()).size());

            var allDetails = session.inspectedEvents().stream().map(EventInspector.Entry::jsonDetail).toList().toString();
            for (var suppressed : List.of("new.private.event", "synthetic-private-id", "synthetic-private-response",
                    "synthetic-secret", "c2VjcmV0", "AQIDBA==", "synthetic-personal-text", "synthetic-user-message")) {
                assertFalse(allDetails.contains(suppressed));
            }
        }
        assertTrue(session.inspectedEvents().isEmpty());
        transport.attempts.getFirst().text("{\"type\":\"rate_limits.updated\"}", true);
        assertTrue(session.inspectedEvents().isEmpty());
    }

    @Test
    void recordsTheInvalidEventThatEndsTheSession() {
        var transport = new FakeTransport();
        try (var session = new RealtimeSession(transport, () -> {})) {
            session.connect(RealtimeSession.DEFAULT_MODEL);
            var socket = transport.attempts.getFirst();
            socket.ready();
            socket.text("{\"type\":\"response.output_text.delta\",\"delta\":\"synthetic-private-text\"}", true);

            var invalid = session.inspectedEvents().getLast();
            assertEquals("Invalid event", invalid.type());
            assertEquals(EventInspector.Direction.INCOMING, invalid.direction());
            assertNull(invalid.eventId());
            assertFalse(invalid.jsonDetail().contains("synthetic-private-text"));
            assertEquals(new RealtimeSession.Status(RealtimeSession.State.ERROR, RealtimeSession.Failure.PROTOCOL),
                    session.status());
        }
    }

    @ParameterizedTest(name = "typeFirst={0}, fragmented={1}")
    @CsvSource({"true, false", "false, false", "false, true"})
    void inspectsUnknownEventsWithUnrelatedSessionAndStreamingFields(boolean typeFirst, boolean fragmented)
            throws Exception {
        var transport = new FakeTransport();
        var speaker = new FakeSpeaker();
        try (var session = new RealtimeSession(transport, () -> {},
                new FakeMicrophone().microphone(), speaker.playback())) {
            session.connect(RealtimeSession.DEFAULT_MODEL);
            var socket = transport.attempts.getFirst();
            socket.ready();
            socket.text("""
                    {"type":"conversation.created","event_id":"synthetic-private-provider-id"}
                    """, true);
            var before = session.inspectedEvents();
            var alias = before.getLast().eventId();
            assertNotNull(alias);
            assertTrue(alias.matches("server-[0-9a-f]{24}"));
            int writes = socket.writes.size();
            var type = "\"type\":\"synthetic-private-event-type\"";
            var payload = """
                    "session":{"max_output_tokens":2147483648,"instructions":"synthetic-private-instructions"},
                    "event_id":"synthetic-private-provider-id","delta":"%s","response_id":"%s",
                    "output_index":2147483648,"content_index":2147483649,"transcript":"synthetic-private-transcript"
                    """.formatted("!synthetic-private-delta".repeat(4096),
                            "r".repeat(SessionProtocol.MAX_ID_CHARS + 1));

            if (fragmented) {
                socket.text("{" + payload + ",", false);
                assertEquals(before, session.inspectedEvents());
                assertEquals(writes, socket.writes.size());
                socket.text(type + "}", true);
            } else {
                socket.text("{" + (typeFirst ? type + "," + payload : payload + "," + type) + "}", true);
            }

            assertEquals(new RealtimeSession.Status(RealtimeSession.State.READY, null), session.status());
            assertFalse(socket.aborted);
            assertEquals(writes, socket.writes.size());
            assertEquals(RealtimeSession.SpeakerState.IDLE, session.workspace().speaker().state());
            assertTrue(speaker.devices.isEmpty());
            var after = session.inspectedEvents();
            assertEquals(before.size() + 1, after.size());
            assertEquals(before, after.subList(0, before.size()));
            var unknown = after.getLast();
            assertEquals(alias, unknown.eventId());
            assertEquals(json.createObjectNode()
                            .put("timestamp", unknown.timestamp().toString())
                            .put("direction", "incoming")
                            .put("type", "Unknown event")
                            .put("event_id", alias),
                    json.readTree(unknown.jsonDetail()));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unknownEventsNeverReadTheSessionPayload(boolean typeFirst) throws Exception {
        var protocol = new SessionProtocol(new LocalTools());
        var type = "\"type\":\"synthetic.future.event\"";
        var payload = """
                "session":{"type":"realtime","id":"synthetic-session"},"event_id":"synthetic-event",
                "response_id":"synthetic-response","item_id":"synthetic-item","delta":"synthetic-delta"
                """;

        var unknown = protocol.parse("{" + (typeFirst ? type + "," + payload : payload + "," + type) + "}");

        assertEquals(0, protocol.sessionTreeReads());
        assertEquals(new SessionProtocol.Event("synthetic.future.event", "synthetic-event",
                null, null, null, null, null), unknown);

        var created = protocol.parse("""
                {"type":"session.created","session":{"type":"realtime","id":"synthetic-session"}}
                """);

        assertEquals(1, protocol.sessionTreeReads());
        assertEquals("synthetic-session", created.configuration().sessionId());
    }

    @Test
    void commandDiagnosticsExcludeThePayload() {
        var protocol = new SessionProtocol(new LocalTools());
        var append = protocol.appendAudio("rvl-1-audio-1", new byte[] {1, 2, 3, 4});
        assertFalse(append.toString().contains(append.message()));
        assertFalse(append.toString().contains("AQIDBA=="));
        assertTrue(append.toString().contains("audioBytes=4"));
        assertFalse(SessionProtocol.CANCEL_RESPONSE.toString().contains(SessionProtocol.CANCEL_RESPONSE.message()));
    }
}
