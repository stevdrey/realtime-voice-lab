package io.github.stevdrey.realtimevoicelab.realtime;

import java.io.IOException;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.Failure;
import io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.State;
import io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.TranscriptionModel;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Mode;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Model;
import io.github.stevdrey.realtimevoicelab.realtime.RoleDefinition.WorkspaceCapability;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Preset;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.ToolPreset;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.TurnDetection;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Voice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class RealtimeSettingsTest {
    private static final SessionSettings DEFAULT = SessionSettings.DEFAULT;
    private final FakeTransport transport = new FakeTransport();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void appliesSelectedModelVoiceModeAndEditedPresetOnConnect() throws Exception {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var requested = new SessionSettings(Model.STANDARD, Voice.CEDAR, Mode.TEXT,
                    Preset.ENGLISH_COACH.instructions() + "\nUse the example \"hello\".",
                    TurnDetection.MANUAL, ToolPreset.DEMO_COUNTER, Preset.ENGLISH_COACH.role());
            assertTrue(session.configure(requested, State.DISCONNECTED));
            var socket = open(session);
            assertEquals(Model.STANDARD.id(), socket.model);
            var update = json.readTree(socket.writes.getFirst());
            assertEquals("cedar", update.at("/session/audio/output/voice").textValue());
            assertEquals("text", update.at("/session/output_modalities/0").textValue());
            assertEquals(requested.instructions(), update.at("/session/instructions").textValue());
            assertEquals("calculate_workspace_counter", update.at("/session/tools/0/name").textValue());
            assertEquals("auto", update.at("/session/tool_choice").textValue());
            assertTrue(update.at("/session/model").isMissingNode());
            assertEquals(State.CONNECTING, session.status().state());
            assertFalse(session.workspace().canSend());

            socket.textWrite.complete(socket);
            socket.updated(requested, null);
            assertEquals(State.READY, session.status().state());
            assertEquals("english-coach", session.workspace().settings().values().role().id());
            assertEquals(WorkspaceCapability.NONE, requested.workspaceCapability());
            assertFalse(session.workspace().microphone().canStart());
            assertFalse(session.startAudio());
            assertTrue(session.sendText("Synthetic text."));
        }
    }

    @Test
    void serializesLiveUpdatesAndKeepsThePreviousSettingsUntilTheWriteAndAckComplete() throws Exception {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = ready(session);
            var requested = new SessionSettings(Model.MINI, Voice.CEDAR, Mode.TEXT,
                    "Synthetic updated instructions.");
            socket.text("""
                    {"type":"response.output_audio.done","response_id":"cancelled-before-audio","item_id":"item",
                     "output_index":0,"content_index":0}
                    """, true);
            assertFalse(session.workspace().settings().voiceLocked());
            var write = new CompletableFuture<WebSocket>();
            socket.nextTurnWrite = write;
            assertTrue(session.configure(requested, State.READY));
            assertEquals("cedar", json.readTree(socket.writes.getLast()).at("/session/audio/output/voice").textValue());
            assertTrue(session.workspace().settings().applying());
            assertFalse(session.configure(DEFAULT, State.READY));
            assertFalse(session.sendText("Too early."));
            assertFalse(session.startAudio());

            socket.text("""
                    {"type":"session.updated","session":{"type":"realtime","id":"unrelated"}}
                    """, true);
            socket.updated(requested, null);
            assertEquals(DEFAULT, session.workspace().settings().values());
            assertEquals(RoleDefinition.FREE_CONVERSATION, session.workspace().settings().values().role());
            assertTrue(session.workspace().settings().applying());
            write.complete(socket);
            assertEquals(requested, session.workspace().settings().values());
            assertEquals(RoleDefinition.FREE_CONVERSATION, session.workspace().settings().values().role());
            assertFalse(session.workspace().settings().applying());
            assertTrue(session.workspace().canSend());
            assertFalse(session.workspace().microphone().canStart());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closesTheProviderSessionForARoleOnlyChangeEvenWithTheSamePrompt(boolean closeTimesOut) {
        var deadlines = new ArrayList<CompletableFuture<Void>>();
        try (var session = new RealtimeSession(transport, () -> {}, Duration.ofSeconds(15), Duration.ofSeconds(3),
                () -> 0, nanos -> {
                    var deadline = new CompletableFuture<Void>();
                    deadlines.add(deadline);
                    return deadline;
                })) {
            var socket = ready(session);
            int writes = socket.writes.size();
            var coach = new SessionSettings(DEFAULT.model(), DEFAULT.voice(), DEFAULT.mode(), DEFAULT.instructions(),
                    DEFAULT.turnDetection(), DEFAULT.toolPreset(), RoleDefinition.ENGLISH_COACH);

            assertTrue(session.configure(coach, State.READY));
            assertEquals(writes, socket.writes.size());
            assertEquals(State.CLOSING, session.status().state());
            assertEquals(DEFAULT, session.workspace().settings().values());
            assertFalse(session.workspace().canSend());
            assertEquals(1, socket.closeWrites);
            if (closeTimesOut) {
                deadlines.getLast().completeExceptionally(new IOException("Synthetic close deadline"));
            } else {
                socket.peerClose(WebSocket.NORMAL_CLOSURE, "");
            }
            assertEquals(closeTimesOut, socket.aborted);
            assertEquals(State.DISCONNECTED, session.status().state());
            assertTrue(session.inspectedEvents().isEmpty());
            assertEquals(1, transport.attempts.size());
            assertEquals("english-coach", session.workspace().settings().values().role().id());
        }
    }

    @Test
    void storesTextModeVadPreferenceWithoutAnUpdateAndAcknowledgesEffectiveAudioChanges() throws Exception {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var freeText = new SessionSettings(DEFAULT.model(), DEFAULT.voice(), Mode.TEXT, DEFAULT.instructions(),
                    TurnDetection.MANUAL, DEFAULT.toolPreset(), RoleDefinition.FREE_CONVERSATION);
            assertTrue(session.configure(freeText, State.DISCONNECTED));
            var socket = open(session);
            socket.textWrite.complete(socket);
            socket.updated(freeText, null);
            assertEquals(State.READY, session.status().state());
            int writes = socket.writes.size();

            var coachText = new SessionSettings(freeText.model(), freeText.voice(), Mode.TEXT, freeText.instructions(),
                    TurnDetection.SERVER_VAD, freeText.toolPreset(), freeText.role());
            assertTrue(session.configure(coachText, State.READY));
            assertEquals(writes, socket.writes.size());
            assertEquals(coachText, session.workspace().settings().values());
            assertFalse(session.workspace().settings().applying());
            assertTrue(session.workspace().canSend());

            var coachAudio = new SessionSettings(coachText.model(), coachText.voice(), Mode.AUDIO,
                    coachText.instructions(), coachText.turnDetection(), coachText.toolPreset(), coachText.role());
            assertTrue(session.configure(coachAudio, State.READY));
            assertEquals(writes + 1, socket.writes.size());
            var update = json.readTree(socket.writes.getLast());
            assertEquals("server_vad", update.at("/session/audio/input/turn_detection/type").textValue());
            assertTrue(session.workspace().settings().applying());
            assertEquals(coachText, session.workspace().settings().values());
            socket.updated(coachAudio, null);
            assertEquals(coachAudio, session.workspace().settings().values());
            assertTrue(session.workspace().microphone().canStart());

            var semanticVad = new SessionSettings(coachAudio.model(), coachAudio.voice(), Mode.AUDIO,
                    coachAudio.instructions(), TurnDetection.SEMANTIC_VAD, coachAudio.toolPreset(), coachAudio.role());
            assertTrue(session.configure(semanticVad, State.READY));
            assertEquals(writes + 2, socket.writes.size());
            update = json.readTree(socket.writes.getLast());
            assertEquals("semantic_vad", update.at("/session/audio/input/turn_detection/type").textValue());
            assertTrue(session.workspace().settings().applying());
            assertFalse(session.workspace().canSend());
            assertEquals(coachAudio, session.workspace().settings().values());
            socket.updated(semanticVad, null);
            assertEquals(semanticVad, session.workspace().settings().values());
            assertFalse(session.workspace().settings().applying());
            assertTrue(session.workspace().canSend());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restoresPcmOutputWhenSwitchingFromTextToAudio(boolean voiceLocked) throws Exception {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = ready(session);
            if (voiceLocked) {
                emitSyntheticAudio(socket);
            }
            assertEquals(voiceLocked, session.workspace().settings().voiceLocked());
            var text = switchToTextWithNonPcmOutput(session, socket);
            var write = new CompletableFuture<WebSocket>();
            socket.nextTurnWrite = write;

            assertTrue(session.configure(DEFAULT, State.READY));
            var update = json.readTree(socket.writes.getLast());
            assertEquals("audio/pcm", update.at("/session/audio/output/format/type").textValue());
            assertEquals(24_000, update.at("/session/audio/output/format/rate").intValue());
            assertTrue(update.at("/session/audio/output/voice").isMissingNode());
            assertEquals(text, session.workspace().settings().values());
            assertFalse(session.workspace().microphone().canStart());
            socket.updated(DEFAULT, null);
            assertTrue(session.workspace().settings().applying());
            assertEquals(text, session.workspace().settings().values());
            write.complete(socket);

            assertEquals(DEFAULT, session.workspace().settings().values());
            assertFalse(session.workspace().settings().applying());
            assertEquals(voiceLocked, session.workspace().settings().voiceLocked());
            assertTrue(session.workspace().microphone().canStart());
        }
    }

    @Test
    void rejectsNonPcmOutputWhenReturningToAudio() {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = ready(session);
            var text = switchToTextWithNonPcmOutput(session, socket);

            assertTrue(session.configure(DEFAULT, State.READY));
            socket.updated(DEFAULT, null, "audio/pcmu");

            assertEquals(new RealtimeSession.Status(State.ERROR, Failure.PROTOCOL), session.status());
            assertEquals(text, session.workspace().settings().values());
            assertTrue(socket.aborted);
            assertFalse(session.workspace().microphone().canStart());
        }
    }

    @Test
    void disconnectsDuringASettingsWriteAndIgnoresTheOldSocketsConfirmation() {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = ready(session);
            var requested = new SessionSettings(Model.MINI, Voice.CEDAR, Mode.TEXT,
                    "Synthetic updated instructions.");
            var write = new CompletableFuture<WebSocket>();
            socket.nextTurnWrite = write;
            assertTrue(session.configure(requested, State.READY));
            session.disconnect();
            assertTrue(socket.aborted);
            assertEquals(0, socket.closeWrites);
            var retry = ready(session);

            write.complete(socket);
            socket.updated(requested, null);
            assertEquals(State.READY, session.status().state());
            assertEquals(DEFAULT, session.workspace().settings().values());
            assertFalse(retry.aborted);
        }
    }

    @Test
    void requiresReconnectForModelAndLocksVoiceAfterAudioEvenWithoutLocalPlayback() throws Exception {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = ready(session);
            var modelChange = new SessionSettings(Model.STANDARD, Voice.CEDAR, Mode.AUDIO, DEFAULT.instructions());
            var voiceChange = new SessionSettings(Model.MINI, Voice.CEDAR, Mode.AUDIO, DEFAULT.instructions());
            assertFalse(session.configure(modelChange, State.READY));
            emitSyntheticAudio(socket);
            assertTrue(session.workspace().settings().voiceLocked());
            assertFalse(session.configure(voiceChange, State.READY));
            assertEquals(1, socket.writes.size());

            var promptChange = new SessionSettings(Model.MINI, Voice.MARIN, Mode.AUDIO, "Synthetic prompt.");
            assertTrue(session.configure(promptChange, State.READY));
            assertTrue(json.readTree(socket.writes.getLast()).at("/session/audio").isMissingNode());
            socket.updated(promptChange, null);
            assertEquals(promptChange, session.workspace().settings().values());
            assertTrue(session.workspace().settings().voiceLocked());
            assertTrue(session.inspectedEvents().stream().noneMatch(event -> event.jsonDetail()
                    .contains(promptChange.instructions())));
            assertFalse(promptChange.toString().contains(promptChange.instructions()));

            session.disconnect();
            socket.peerClose(1000, "");
            assertTrue(session.configure(modelChange, State.DISCONNECTED));
            var retry = open(session);
            retry.textWrite.complete(retry);
            retry.updated(modelChange, null);
            assertEquals(Model.STANDARD.id(), retry.model);
            assertFalse(session.workspace().settings().voiceLocked());
        }
    }

    @Test
    void reportsCorrelatedProviderRejectionAndIgnoresLateAcknowledgements() throws Exception {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = ready(session);
            var requested = new SessionSettings(Model.MINI, Voice.MARIN, Mode.TEXT, "Synthetic edit.");
            assertTrue(session.configure(requested, State.READY));
            reject(socket, "unrelated");
            assertTrue(session.workspace().settings().applying());
            var eventId = json.readTree(socket.writes.getLast()).path("event_id").textValue();
            reject(socket, eventId);
            assertEquals(new RealtimeSession.Status(State.ERROR, Failure.SETTINGS_REJECTED), session.status());
            assertTrue(socket.aborted);
            socket.updated(requested, null);
            assertEquals(DEFAULT, session.workspace().settings().values());
            assertFalse(session.workspace().canSend());
            assertTrue(session.inspectedEvents().stream().noneMatch(event -> event.jsonDetail().contains("private")));
        }
    }

    @Test
    void abortsAnUnacknowledgedLiveUpdateAtItsDeadline() {
        var deadlines = new ArrayList<CompletableFuture<Void>>();
        try (var session = new RealtimeSession(transport, () -> {}, Duration.ofSeconds(15), Duration.ofSeconds(3),
                () -> 0, nanos -> {
                    var deadline = new CompletableFuture<Void>();
                    deadlines.add(deadline);
                    return deadline;
                })) {
            var socket = ready(session);
            assertTrue(session.configure(new SessionSettings(Model.MINI, Voice.CEDAR, Mode.TEXT, ""), State.READY));
            deadlines.getLast().completeExceptionally(new IOException("Synthetic deadline"));
            assertEquals(new RealtimeSession.Status(State.ERROR, Failure.SETTINGS_TIMEOUT), session.status());
            assertTrue(socket.aborted);
            assertEquals(DEFAULT, session.workspace().settings().values());
        }
    }

    @ParameterizedTest
    @EnumSource(Mismatch.class)
    void refusesAnAcknowledgementThatChangesEffectiveSettings(Mismatch mismatch) {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = open(session);
            socket.textWrite.complete(socket);
            var acknowledged = switch (mismatch) {
                case MODEL -> new SessionSettings(Model.STANDARD, Voice.MARIN, Mode.AUDIO, DEFAULT.instructions());
                case VOICE -> new SessionSettings(Model.MINI, Voice.CEDAR, Mode.AUDIO, DEFAULT.instructions());
                case MODE -> new SessionSettings(Model.MINI, Voice.MARIN, Mode.TEXT, DEFAULT.instructions());
                case INSTRUCTIONS -> new SessionSettings(Model.MINI, Voice.MARIN, Mode.AUDIO, "");
            };
            socket.updated(acknowledged, null);
            assertEquals(new RealtimeSession.Status(State.ERROR, Failure.SETTINGS_MISMATCH), session.status());
            assertTrue(socket.aborted);
        }
    }

    @Test
    void rejectsNonAllowlistedModelsAndOversizedInstructionsBeforeTransport() {
        try (var session = new RealtimeSession(transport, () -> {})) {
            session.connect("unsupported-model");
            assertEquals(new RealtimeSession.Status(State.ERROR, Failure.SETTINGS_REJECTED), session.status());
            assertThrows(IllegalArgumentException.class, () -> new SessionSettings(Model.MINI, Voice.MARIN, Mode.AUDIO,
                    "a".repeat(SessionSettings.MAX_INSTRUCTION_CHARS + 1)));
            assertTrue(transport.attempts.isEmpty());
        }
    }

    @Test
    void acceptsADatedSnapshotOfTheRequestedModelOnly() {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = open(session);
            socket.textWrite.complete(socket);
            socket.text(acknowledgement("gpt-realtime-2.1-mini-2026-01-01"), true);
            assertEquals(State.READY, session.status().state());
        }
        try (var session = new RealtimeSession(transport, () -> {})) {
            assertTrue(session.configure(new SessionSettings(Model.STANDARD, Voice.MARIN, Mode.AUDIO,
                    DEFAULT.instructions()), State.DISCONNECTED));
            var socket = open(session);
            socket.textWrite.complete(socket);
            socket.text(acknowledgement("gpt-realtime-2.1-mini-2026-01-01"), true);
            assertEquals(new RealtimeSession.Status(State.ERROR, Failure.SETTINGS_MISMATCH), session.status());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"other\"", "null"})
    void failsSetupOnAnyProviderErrorWithoutBlamingSettings(String eventId) {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = open(session);
            socket.text("""
                    {"type":"error","error":{"event_id":%s,"message":"synthetic"}}
                    """.formatted(eventId), true);
            assertEquals(new RealtimeSession.Status(State.ERROR, Failure.PROVIDER), session.status());
            assertTrue(socket.aborted);
        }
    }

    @Test
    void doesNotBlameSettingsForAnUncorrelatedErrorDuringALiveUpdate() {
        try (var session = new RealtimeSession(transport, () -> {})) {
            var socket = ready(session);
            assertTrue(session.configure(new SessionSettings(Model.MINI, Voice.MARIN, Mode.TEXT, ""), State.READY));
            socket.text("""
                    {"type":"error","error":{"message":"synthetic"}}
                    """, true);
            assertEquals(new RealtimeSession.Status(State.ERROR, Failure.PROVIDER), session.status());
        }
    }

    private static String acknowledgement(String model) {
        return FakeTransport.withToolConfiguration("""
                {"type":"session.updated","session":{"type":"realtime","id":"test-session","max_output_tokens":512,
                 "model":"%s","instructions":"Respond briefly.","output_modalities":["audio"],
                 "audio":{"input":{"format":{"type":"audio/pcm","rate":24000},"turn_detection":null,"transcription":null},
                          "output":{"voice":"marin","format":{"type":"audio/pcm","rate":24000}}}}}
                """.formatted(model));
    }

    private FakeTransport.Socket open(RealtimeSession session) {
        session.connectSelected(TranscriptionModel.OFF);
        var socket = transport.attempts.getLast();
        socket.opened();
        socket.created();
        return socket;
    }

    private FakeTransport.Socket ready(RealtimeSession session) {
        var socket = open(session);
        socket.textWrite.complete(socket);
        socket.updated();
        assertEquals(State.READY, session.status().state());
        return socket;
    }

    private SessionSettings switchToTextWithNonPcmOutput(RealtimeSession session, FakeTransport.Socket socket) {
        var text = new SessionSettings(DEFAULT.model(), DEFAULT.voice(), Mode.TEXT, DEFAULT.instructions());
        assertTrue(session.configure(text, State.READY));
        socket.updated(text, null, "audio/pcmu");
        assertEquals(State.READY, session.status().state());
        assertEquals(text, session.workspace().settings().values());
        return text;
    }

    private void emitSyntheticAudio(FakeTransport.Socket socket) {
        socket.text("""
                {"type":"response.output_audio.delta","response_id":"synthetic-audio","item_id":"item",
                 "output_index":0,"content_index":0,"delta":"AAA="}
                """, true);
    }

    private void reject(FakeTransport.Socket socket, String id) {
        socket.text("""
                {"type":"error","error":{"event_id":"%s","message":"private synthetic provider detail"}}
                """.formatted(id), true);
    }

    private enum Mismatch {
        MODEL, VOICE, MODE, INSTRUCTIONS
    }
}
