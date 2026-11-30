package io.github.stevdrey.realtimevoicelab.realtime;

import java.io.IOException;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.stevdrey.realtimevoicelab.audio.FakeMicrophone;
import io.github.stevdrey.realtimevoicelab.audio.FakeSpeaker;
import io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.TranscriptionModel;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Mode;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.ToolPreset;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Batch;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.SetWidgetPresence;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Widget;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationHistory;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationHistory.Origin;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationState;
import io.github.stevdrey.realtimevoicelab.ui.theme.ThemeTokens;
import io.github.stevdrey.realtimevoicelab.ui.theme.ThemeTokens.Density;
import io.github.stevdrey.realtimevoicelab.ui.theme.WorkspaceAppearance;
import io.github.stevdrey.realtimevoicelab.ui.theme.WorkspaceAppearance.BuiltIn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.Failure;
import static io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.State;
import static io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.TurnState;
import static org.junit.jupiter.api.Assertions.*;

class RealtimeToolCallingTest {
    private static final String COUNTER = "calculate_workspace_counter";
    private static final String ARGUMENTS = "{\"current\":40,\"delta\":2}";
    private static final String SET_WIDGET = "setWorkspaceWidget";
    private static final String ADD_COUNT = "{\"widget\":\"turn-count\",\"action\":\"add\"}";
    private final ObjectMapper json = new ObjectMapper();
    private final FakeTransport transport = new FakeTransport();
    private final FakeMicrophone microphone = new FakeMicrophone();
    private final FakeSpeaker speaker = new FakeSpeaker();
    private final ArrayDeque<Runnable> workspaceTasks = new ArrayDeque<>();
    private final AtomicLong now = new AtomicLong(Long.MAX_VALUE - Duration.ofSeconds(1).toNanos());
    private Runnable renderLayout = () -> {};
    private final UiMutationHistory layout = new UiMutationHistory(state -> renderLayout.run());
    private LongSupplier clock = now::get;
    private CompletableFuture<Void> latestDeadline;
    private final RealtimeSession session = new RealtimeSession(transport, () -> {},
            Duration.ofSeconds(15), Duration.ofSeconds(3), () -> clock.getAsLong(),
            nanos -> latestDeadline = new CompletableFuture<>(), microphone.microphone(),
            speaker.playback(), () -> {}, workspaceTasks::addLast, SessionPricing.load(null, null), layout);
    private FakeTransport.Socket socket;

    @BeforeEach
    void connect() {
        session.connect(RealtimeSession.DEFAULT_MODEL);
        socket = transport.attempts.getLast();
        socket.ready();
        assertEquals(State.READY, session.status().state());
    }

    @AfterEach
    void close() {
        session.close();
    }

    @Test
    void declaresTheExactLocalFunctionAndChecksTheEffectiveConfiguration() throws Exception {
        var configured = json.readTree(socket.writes.getFirst()).path("session");
        assertEquals("auto", configured.path("tool_choice").textValue());
        assertEquals(1, configured.path("tools").size());
        var tool = configured.path("tools").get(0);
        assertEquals("function", tool.path("type").textValue());
        assertEquals(COUNTER, tool.path("name").textValue());
        assertEquals(json.readTree("""
                {"type":"object","additionalProperties":false,"required":["current","delta"],
                 "properties":{"current":{"type":"integer","minimum":0,"maximum":100},
                               "delta":{"type":"integer","minimum":-10,"maximum":10}}}
                """), tool.path("parameters"));

        var settings = new SessionSettings(SessionSettings.Model.MINI, SessionSettings.Voice.MARIN,
                SessionSettings.Mode.AUDIO, "New instructions");
        assertTrue(session.configure(settings, State.READY));
        socket.text("""
                {"type":"session.updated","session":{"type":"realtime","id":"test-session","max_output_tokens":512,
                 "tool_choice":"auto","tools":[{"type":"mcp","server_label":"unexpected"}],
                 "model":"gpt-realtime-2.1-mini","instructions":"New instructions","output_modalities":["audio"],
                 "audio":{"input":{"turn_detection":null},
                          "output":{"voice":"marin","format":{"type":"audio/pcm","rate":24000}}}}}
                """, true);
        assertFailure(Failure.SETTINGS_MISMATCH);
    }

    @Test
    void acceptsANormalizedEchoButRejectsChangedBounds() throws Exception {
        var tools = new LocalTools();
        var normalized = json.readTree("""
                {"tool_choice":"auto","tools":[{"type":"function","name":"calculate_workspace_counter",
                 "parameters":{"type":"object","strict":true,"required":["delta","current"],
                  "properties":{"current":{"type":"integer","minimum":0.0,"maximum":100},
                                "delta":{"type":"integer","minimum":-10,"maximum":10.0}}}}]}
                """);
        assertEquals(ToolPreset.DEMO_COUNTER, tools.confirmedPreset(normalized));
        ObjectNode changed = normalized.deepCopy();
        ((ObjectNode) changed.at("/tools/0/parameters/properties/current")).put("maximum", 50);
        assertNull(tools.confirmedPreset(changed));
        ObjectNode open = normalized.deepCopy();
        ((ObjectNode) open.at("/tools/0/parameters")).put("additionalProperties", true);
        assertNull(tools.confirmedPreset(open));
    }

    @Test
    void requiresExplicitWorkspacePresetAndChecksTheEcho() throws Exception {
        assertFalse(session.configure(workspaceSettings(), State.READY));
        assertCallError(call("disabled", "resetWorkspace", "{}"), "disabled", "unknown_tool");
        assertCallError(call("theme_disabled", "applyWorkspaceTheme", "{\"theme\":\"ocean\"}"),
                "theme_disabled", "unknown_tool");
        assertTrue(workspaceTasks.isEmpty());
        assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());

        openWorkspaceSession();
        var configured = json.readTree(socket.writes.getFirst()).path("session");
        assertEquals("auto", configured.path("tool_choice").textValue());
        assertEquals(List.of("changeColor", "setTheme", "incrementCounter", "resetWorkspace",
                        "queryWorkspaceTheme", "previewWorkspaceTheme", "applyWorkspaceTheme", "undoWorkspaceTheme",
                        SET_WIDGET),
                configured.path("tools").valueStream().map(tool -> tool.path("name").textValue()).toList());
        assertEquals(List.of("indigo", "blue", "green", "amber"),
                configured.at("/tools/0/parameters/properties/color/enum").valueStream()
                        .map(JsonNode::textValue).toList());
        for (int index : List.of(5, 6)) {
            assertEquals(json.readTree("""
                    {"type":"object","additionalProperties":false,"required":["theme"],
                     "properties":{"theme":{"type":"string","enum":["default","ocean"]}}}
                    """), configured.at("/tools/" + index + "/parameters"));
        }
        assertEquals(json.readTree("""
                {"type":"object","additionalProperties":false,"required":["widget","action"],
                 "properties":{"widget":{"type":"string","enum":["turn-count","input-transcription"]},
                               "action":{"type":"string","enum":["add","remove"]}}}
                """), configured.at("/tools/8/parameters"));
        ObjectNode unsafe = configured.deepCopy();
        ((ObjectNode) unsafe.at("/tools/8/parameters/properties/widget")).putArray("enum")
                .add("turn-count").add("mic-button");
        assertNull(new LocalTools().confirmedPreset(unsafe));
        ObjectNode changed = configured.deepCopy();
        ((ObjectNode) changed.at("/tools/5/parameters/properties/theme")).putArray("enum").add("default").add("custom");
        assertNull(new LocalTools().confirmedPreset(changed));
        socket.updated(); // The provider echoed the demo preset instead of the requested workspace.
        assertFailure(Failure.SETTINGS_MISMATCH);
        assertTrue(workspaceTasks.isEmpty());
    }

    @Test
    void queriesPreviewsAppliesAndUndoesBuiltInsWhileKeepingCustomTokensLocal() throws Exception {
        connectWorkspace();
        var defaults = ThemeTokens.defaults();
        var custom = new ThemeTokens(defaults.colors(), defaults.typography(), defaults.spacing(), defaults.radii(),
                new Density(42, 62));
        assertTrue(session.selectWorkspaceTheme(custom));

        var key = startTurn("preview");
        socket.text(done("preview", "completed", key,
                call("preview_ocean", "previewWorkspaceTheme", "{\"theme\":\"ocean\"}"),
                call("query", "queryWorkspaceTheme", "{}")), true);
        assertSame(custom, session.appearance().displayed());
        workspaceTasks.removeFirst().run();
        assertSame(custom, session.appearance().committed());
        assertSame(BuiltIn.OCEAN.tokens(), session.appearance().displayed());
        assertOutput(lastWrite(), "preview_ocean", """
                {"ok":true,"theme":"custom","preview":"ocean","canUndo":true}
                """);
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "query", """
                {"ok":true,"theme":"custom","preview":"ocean","canUndo":true,"availableThemes":["default","ocean"]}
                """);
        acknowledge(lastWrite());
        assertEquals("none", lastWrite().at("/response/tool_choice").textValue());
        socket.text(done("preview_follow_up", "completed", requestKey(lastWrite())), true);
        assertSame(BuiltIn.OCEAN, session.appearance().preview());

        key = startTurn("apply");
        socket.text(done("apply", "completed", key,
                call("apply_ocean", "applyWorkspaceTheme", "{\"theme\":\"ocean\"}"),
                call("apply_same", "applyWorkspaceTheme", "{\"theme\":\"ocean\"}")), true);
        workspaceTasks.removeFirst().run();
        assertSame(BuiltIn.OCEAN.tokens(), session.appearance().committed());
        assertSame(custom, session.appearance().previous());
        assertNull(session.appearance().preview());
        for (var id : List.of("apply_ocean", "apply_same")) {
            assertOutput(lastWrite(), id, """
                    {"ok":true,"theme":"ocean","preview":null,"canUndo":true}
                    """);
            acknowledge(lastWrite());
        }
        socket.text(done("apply_follow_up", "completed", requestKey(lastWrite())), true);

        key = startTurn("undo");
        socket.text(done("undo", "completed", key,
                call("preview_default", "previewWorkspaceTheme", "{\"theme\":\"default\"}"),
                call("undo_preview", "undoWorkspaceTheme", "{}"),
                call("undo_apply", "undoWorkspaceTheme", "{}"),
                call("no_undo", "undoWorkspaceTheme", "{}")), true);
        workspaceTasks.removeFirst().run();
        assertSame(custom, session.appearance().displayed());
        assertNull(session.appearance().previous());
        assertOutput(lastWrite(), "preview_default", """
                {"ok":true,"theme":"ocean","preview":"default","canUndo":true}
                """);
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "undo_preview", """
                {"ok":true,"theme":"ocean","preview":null,"canUndo":true}
                """);
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "undo_apply", """
                {"ok":true,"theme":"custom","preview":null,"canUndo":false}
                """);
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "no_undo", """
                {"ok":false,"error":"nothing_to_undo"}
                """);
    }

    @Test
    void appliesCompositeWorkspaceCallsInOrderAndIgnoresDuplicateIds() throws Exception {
        connectWorkspace();
        var key = startTurn("composite");
        int initialWrites = socket.writes.size();
        signal("composite", "count");
        assertTrue(workspaceTasks.isEmpty());
        assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());
        var terminal = done("composite", "completed", key,
                call("color", "changeColor", "{\"color\":\"blue\"}"),
                call("theme", "setTheme", "{\"theme\":\"midnight\"}"),
                call("count", "incrementCounter", "{\"delta\":7}"),
                call("count", "incrementCounter", "{\"delta\":3}"));
        socket.text(terminal, true);
        socket.text(terminal, true);
        assertEquals(initialWrites, socket.writes.size());
        assertEquals(1, workspaceTasks.size());
        assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());
        workspaceTasks.removeFirst().run();

        assertEquals(new ToyWorkspace(ToyWorkspace.Color.BLUE, ToyWorkspace.Theme.MIDNIGHT, 7),
                session.workspace().toy());
        assertOutput(lastWrite(), "color", """
                {"ok":true,"color":"blue","theme":"slate","counter":0}
                """);
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "theme", """
                {"ok":true,"color":"blue","theme":"midnight","counter":0}
                """);
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "count", """
                {"ok":true,"color":"blue","theme":"midnight","counter":7}
                """);
        acknowledge(lastWrite());
        assertEquals("none", lastWrite().at("/response/tool_choice").textValue());
        assertEquals(initialWrites + 4, socket.writes.size());
        socket.text(done("composite_follow_up", "completed", requestKey(lastWrite())), true);

        key = startTurn("reset");
        socket.text(done("reset", "completed", key, call("count", "incrementCounter", "{\"delta\":10}"),
                call("reset", "resetWorkspace", "{}")), true);
        workspaceTasks.removeFirst().run();
        assertOutput(lastWrite(), "reset", """
                {"ok":true,"color":"indigo","theme":"slate","counter":0}
                """);
        assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());
        acknowledge(lastWrite());
        assertEquals("none", lastWrite().at("/response/tool_choice").textValue());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            changeColor                 | {"color":"chartreuse"}                   | invalid_arguments
            changeColor                 | {"color":"blue","path":"elsewhere"}      | invalid_arguments
            changeColor                 | {"color":"blue","color":"green"}         | invalid_arguments
            setTheme                    | {"theme":"system"}                       | invalid_arguments
            setTheme                    | {"theme":null}                           | invalid_arguments
            incrementCounter            | {"delta":11}                             | invalid_arguments
            incrementCounter            | {"delta":1.0}                            | invalid_arguments
            incrementCounter            | {"delta":-1}                             | counter_out_of_range
            resetWorkspace              | {"extra":true}                           | invalid_arguments
            calculate_workspace_counter | {"current":40,"delta":2}                 | unknown_tool
            queryWorkspaceTheme          | {"includeProfiles":true}                | invalid_arguments
            previewWorkspaceTheme        | {"theme":"file:///theme.css"}           | invalid_arguments
            previewWorkspaceTheme        | {"theme":"ocean","theme":"default"}     | invalid_arguments
            applyWorkspaceTheme          | {"theme":"custom"}                      | invalid_arguments
            applyWorkspaceTheme          | {"theme":2}                             | invalid_arguments
            applyWorkspaceTheme          | {"theme":"ocean"} {}                    | invalid_arguments
            undoWorkspaceTheme           | {"steps":2}                             | invalid_arguments
            """)
    void invalidWorkspaceCallsReturnFixedErrorsAndKeepState(String name, String arguments, String error)
            throws Exception {
        connectWorkspace();
        var key = startTurn("invalid");
        socket.text(done("invalid", "completed", key, call("invalid", name, arguments)), true);
        workspaceTasks.removeFirst().run();
        assertOutput(lastWrite(), "invalid", "{\"ok\":false,\"error\":\"" + error + "\"}");
        assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());
        assertSame(WorkspaceAppearance.DEFAULT, session.appearance());
    }

    @Test
    void authorizesWidgetChangesOnlyInTheWorkspacePreset() throws Exception {
        var key = startTurn("unauthorized");
        socket.text(done("unauthorized", "completed", key, call("widget", SET_WIDGET, ADD_COUNT)), true);
        assertOutput(lastWrite(), "widget", "{\"ok\":false,\"error\":\"unknown_tool\"}");
        assertTrue(workspaceTasks.isEmpty());
        assertTrue(layout.audit().isEmpty());
        assertSame(UiMutationState.INITIAL, layout.state());
    }

    @Test
    void appliesOrderedWidgetCallsAndAuditsRedactedResults() throws Exception {
        connectWorkspace();
        var key = startTurn("widgets");
        var terminal = done("widgets", "completed", key, call("add", SET_WIDGET, ADD_COUNT),
                call("duplicate", SET_WIDGET, ADD_COUNT),
                call("bad", SET_WIDGET, "{\"widget\":\"private-synthetic-widget\",\"action\":\"add\"}"),
                call("add_transcription", SET_WIDGET, "{\"widget\":\"input-transcription\",\"action\":\"add\"}"),
                call("remove", SET_WIDGET, "{\"widget\":\"turn-count\",\"action\":\"remove\"}"));
        socket.text(terminal, true);
        socket.text(terminal, true);
        assertEquals(1, workspaceTasks.size());
        assertSame(UiMutationState.INITIAL, layout.state());
        workspaceTasks.removeFirst().run();

        assertOutput(lastWrite(), "add", "{\"ok\":true,\"changed\":true}");
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "duplicate", "{\"ok\":false,\"error\":\"duplicate_widget\"}");
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "bad", "{\"ok\":false,\"error\":\"invalid_arguments\"}");
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "add_transcription", "{\"ok\":true,\"changed\":true}");
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "remove", "{\"ok\":true,\"changed\":true}");
        acknowledge(lastWrite());
        assertEquals("none", lastWrite().at("/response/tool_choice").textValue());
        assertEquals(Set.of(Widget.INPUT_TRANSCRIPTION), layout.state().widgets());
        assertEquals(3, layout.state().version());
        assertEquals(List.of(UiMutationRegistry.Status.APPLIED, UiMutationRegistry.Status.APPLIED,
                UiMutationRegistry.Status.INVALID_WIDGET_REQUEST, UiMutationRegistry.Status.DUPLICATE_WIDGET,
                UiMutationRegistry.Status.APPLIED), layout.audit().stream().map(UiMutationHistory.AuditEntry::status)
                .toList());
        assertTrue(layout.audit().stream().allMatch(entry -> entry.origin() == Origin.TOOL));
        assertFalse(layout.audit().toString().contains("private-synthetic"));
        assertFalse(session.inspectedEvents().toString().contains("private-synthetic"));
    }

    @Test
    void reportsViewFailureAndKeepsLaterWidgetsAtTheCapturedRevision() throws Exception {
        connectWorkspace();
        var key = startTurn("failing_view");
        var failOnce = new AtomicBoolean(true);
        renderLayout = () -> {
            if (failOnce.getAndSet(false)) {
                throw new IllegalStateException("synthetic view failure");
            }
        };
        socket.text(done("failing_view", "completed", key, call("first", SET_WIDGET, ADD_COUNT),
                call("second", SET_WIDGET, "{\"widget\":\"input-transcription\",\"action\":\"add\"}")), true);
        workspaceTasks.removeFirst().run();

        assertOutput(lastWrite(), "first", "{\"ok\":false,\"error\":\"view_failed\"}");
        acknowledge(lastWrite());
        assertOutput(lastWrite(), "second", "{\"ok\":true,\"changed\":true}");
        acknowledge(lastWrite());
        assertEquals("none", lastWrite().at("/response/tool_choice").textValue());
        assertEquals(Set.of(Widget.INPUT_TRANSCRIPTION), layout.state().widgets());
        assertEquals(1, layout.state().version());
        assertEquals(List.of(UiMutationRegistry.Status.APPLIED, UiMutationRegistry.Status.VIEW_FAILED),
                layout.audit().stream().map(UiMutationHistory.AuditEntry::status).toList());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsWidgetResultsSupersededByAnOperatorUndo(boolean alreadyQueued) throws Exception {
        connectWorkspace();
        var key = startTurn("stale");
        var terminal = done("stale", "completed", key, call("stale_widget", SET_WIDGET, ADD_COUNT));
        if (alreadyQueued) {
            socket.text(terminal, true);
        }
        var edit = new SetWidgetPresence(Widget.INPUT_TRANSCRIPTION.id(), true);
        assertEquals(UiMutationRegistry.Status.APPLIED, layout.apply(new Batch(0, List.of(edit)), Origin.OPERATOR)
                .status());
        assertEquals(UiMutationRegistry.Status.APPLIED, layout.undo().status());
        if (!alreadyQueued) {
            socket.text(terminal, true);
        }
        workspaceTasks.removeFirst().run();
        assertOutput(lastWrite(), "stale_widget", "{\"ok\":false,\"error\":\"stale_version\"}");
        assertTrue(layout.state().widgets().isEmpty());
        assertEquals(2, layout.state().version());
        assertEquals(UiMutationRegistry.Status.STALE_VERSION, layout.audit().getFirst().status());
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancel", "disconnect", "switch-role", "reconnect-other-role", "reconnect-same-role", "timeout"})
    void queuedWorkspaceBatchCannotMutateAfterItLosesItsTurn(String ending) throws Exception {
        var defaults = SessionSettings.DEFAULT;
        var coach = new SessionSettings(defaults.model(), defaults.voice(), defaults.mode(),
                RoleDefinition.ENGLISH_COACH.instructions(), defaults.turnDetection(), ToolPreset.TOY_WORKSPACE,
                RoleDefinition.ENGLISH_COACH);
        openSession(coach);
        socket.updated(coach, null);
        assertEquals(State.READY, session.status().state());
        var key = startTurn("old");
        socket.text(done("old", "completed", key, call("queued", "incrementCounter", "{\"delta\":5}"),
                call("queued_theme", "applyWorkspaceTheme", "{\"theme\":\"ocean\"}"),
                call("queued_widget", SET_WIDGET, ADD_COUNT)), true);
        assertEquals(1, workspaceTasks.size());
        var oldSocket = socket;
        switch (ending) {
            case "cancel" -> session.cancelTurn();
            case "disconnect" -> session.disconnect();
            case "switch-role" -> {
                assertTrue(session.configure(SessionSettings.DEFAULT, State.READY));
                assertEquals(State.CLOSING, session.status().state());
                oldSocket.peerClose(WebSocket.NORMAL_CLOSURE, "");
                assertEquals(State.DISCONNECTED, session.status().state());
                assertEquals(SessionSettings.DEFAULT, session.workspace().settings().values());
                assertTrue(session.workspace().turns().isEmpty());
                session.connectSelected(TranscriptionModel.OFF);
                socket = transport.attempts.getLast();
                socket.ready();
            }
            case "reconnect-other-role", "reconnect-same-role" -> {
                var next = "reconnect-same-role".equals(ending) ? coach : SessionSettings.DEFAULT;
                openSession(next);
                socket.updated(next, null);
                assertNotSame(oldSocket, socket);
                assertEquals(next, session.workspace().settings().values());
            }
            case "timeout" -> now.addAndGet(RealtimeSession.TOOL_OUTPUT_TIMEOUT.toNanos());
            default -> throw new AssertionError(ending);
        }
        int writes = socket.writes.size();
        int oldWrites = oldSocket.writes.size();
        workspaceTasks.removeFirst().run();
        assertEquals(writes, socket.writes.size());
        assertEquals(oldWrites, oldSocket.writes.size());
        assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());
        assertSame(WorkspaceAppearance.DEFAULT, session.appearance());
        assertSame(UiMutationState.INITIAL, layout.state());
        assertTrue(layout.audit().isEmpty());
        if ("timeout".equals(ending)) {
            assertFailure(Failure.ITEM_ACK_TIMEOUT);
        } else if ("disconnect".equals(ending)) {
            assertEquals(State.CLOSING, session.status().state());
            socket.peerClose(WebSocket.NORMAL_CLOSURE, "");
            assertEquals(State.DISCONNECTED, session.status().state());
        } else {
            assertTrue(session.workspace().canSend());
        }
    }

    @Test
    void switchesDuringAnActiveResponseAndRejectsTheOldRoleToolsAfterReconnect() throws Exception {
        connectWorkspace();
        var key = startTurn("seed");
        socket.text(done("seed", "completed", key, call("seed_counter", "incrementCounter", "{\"delta\":5}")), true);
        workspaceTasks.removeFirst().run();
        acknowledge(lastWrite());
        key = requestKey(lastWrite());
        responseCreated("seed_followup", key);
        socket.text(done("seed_followup", "completed", key, message("Synthetic confirmation.")), true);
        assertEquals(5, session.workspace().toy().counter());

        key = startTurn("old");
        var oldSocket = socket;
        var defaults = SessionSettings.DEFAULT;
        var coach = new SessionSettings(defaults.model(), defaults.voice(), defaults.mode(),
                RoleDefinition.ENGLISH_COACH.instructions(), defaults.turnDetection(), ToolPreset.DEMO_COUNTER,
                RoleDefinition.ENGLISH_COACH);
        int attempts = transport.attempts.size();
        assertTrue(session.configure(coach, State.READY));
        assertEquals(State.CLOSING, session.status().state());
        assertEquals("response.cancel", lastWrite().path("type").textValue());
        assertFalse(session.sendText("Synthetic input while closing."));
        session.connectSelected(TranscriptionModel.OFF);
        assertEquals(attempts, transport.attempts.size());
        var late = done("old", "completed", key, call("late_counter", "incrementCounter", "{\"delta\":9}"));
        oldSocket.text(late, true);
        assertTrue(workspaceTasks.isEmpty());
        oldSocket.peerClose(WebSocket.NORMAL_CLOSURE, "");
        assertEquals(State.DISCONNECTED, session.status().state());
        assertTrue(session.workspace().turns().isEmpty());
        assertTrue(session.inspectedEvents().isEmpty());
        assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());

        session.connectSelected(TranscriptionModel.OFF);
        socket = transport.attempts.getLast();
        socket.opened();
        socket.created();
        socket.textWrite.complete(socket);
        assertEquals(ToolPreset.DEMO_COUNTER, new LocalTools().confirmedPreset(lastWrite().path("session")));
        socket.updated(coach, null);
        oldSocket.text(late, true);
        assertTrue(session.workspace().turns().isEmpty());
        var next = startTurn("new");
        socket.text(done("new", "completed", next, call("wrong_role_tool", "incrementCounter", "{\"delta\":9}")), true);
        assertOutput(lastWrite(), "wrong_role_tool", "{\"ok\":false,\"error\":\"unknown_tool\"}");
        assertTrue(workspaceTasks.isEmpty());
        assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());
    }

    @ParameterizedTest
    @CsvSource({"TEXT, DEMO_COUNTER", "TEXT, TOY_WORKSPACE", "AUDIO, DEMO_COUNTER", "AUDIO, TOY_WORKSPACE"})
    void englishCoachCompletesATurnWithEachModeAndToolPreset(Mode mode, ToolPreset preset) throws Exception {
        var defaults = SessionSettings.DEFAULT;
        var coach = new SessionSettings(defaults.model(), defaults.voice(), mode,
                RoleDefinition.ENGLISH_COACH.instructions(), defaults.turnDetection(), preset, RoleDefinition.ENGLISH_COACH);
        openSession(coach);
        var configured = lastWrite().path("session");
        assertEquals("""
                Help the user practice conversational English. Reply in English and adapt to their level.
                Offer one brief, encouraging correction when useful, then ask one natural follow-up question.""",
                configured.path("instructions").textValue());
        assertEquals(mode.modality(), configured.at("/output_modalities/0").textValue());
        assertEquals(preset, new LocalTools().confirmedPreset(configured));
        socket.updated(coach, null);
        assertEquals(State.READY, session.status().state());

        var key = mode == Mode.AUDIO ? startCoachVoiceTurn() : startTurn("coach");
        assertEquals(mode.modality(), lastWrite().at("/response/output_modalities/0").textValue());
        var tool = preset == ToolPreset.DEMO_COUNTER ? call("counter", COUNTER, ARGUMENTS)
                : call("counter", "incrementCounter", "{\"delta\":2}");
        socket.text(done("coach", "completed", key, tool), true);
        if (preset == ToolPreset.TOY_WORKSPACE) {
            assertEquals(1, workspaceTasks.size());
            workspaceTasks.removeFirst().run();
            assertOutput(lastWrite(), "counter", """
                    {"ok":true,"color":"indigo","theme":"slate","counter":2}
                    """);
            assertEquals(2, session.workspace().toy().counter());
        } else {
            assertTrue(workspaceTasks.isEmpty());
            assertOutput(lastWrite(), "counter", "{\"ok\":true,\"value\":42}");
            assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());
        }
        acknowledge(lastWrite());

        var followUp = lastWrite();
        assertEquals("response.create", followUp.path("type").textValue());
        assertEquals(mode.modality(), followUp.at("/response/output_modalities/0").textValue());
        assertEquals("none", followUp.at("/response/tool_choice").textValue());
        var followUpKey = requestKey(followUp);
        responseCreated("coach_follow_up", followUpKey);
        if (mode == Mode.AUDIO) {
            playCoachReply(followUpKey);
        } else {
            socket.text(done("coach_follow_up", "completed", followUpKey, message("Good practice.")), true);
        }
        var turn = session.workspace().turns().getFirst();
        assertEquals(TurnState.COMPLETED, turn.state());
        assertEquals("Good practice.", turn.output());
        assertTrue(session.workspace().canSend());
    }

    private String startCoachVoiceTurn() throws Exception {
        assertTrue(session.startAudio());
        microphone.queueBlocks(3);
        await(() -> session.workspace().microphone().seconds() >= 0.12);
        int writes = socket.writes.size();
        session.releaseAudio();
        await(() -> socket.writes.size() == writes + 2);
        assertEquals("input_audio_buffer.commit", lastWrite().path("type").textValue());
        socket.text("""
                {"type":"input_audio_buffer.committed","item_id":"coach-input"}
                """, true);
        var key = requestKey(lastWrite());
        responseCreated("coach", key);
        return key;
    }

    private void playCoachReply(String key) throws InterruptedException {
        var pcm = microphone.block(1);
        socket.text("""
                {"type":"response.output_audio.delta","response_id":"coach_follow_up","item_id":"coach-reply",
                 "output_index":0,"content_index":0,"delta":"%s"}
                """.formatted(Base64.getEncoder().encodeToString(pcm)), true);
        socket.text("""
                {"type":"response.output_audio_transcript.done","response_id":"coach_follow_up","item_id":"coach-reply",
                 "output_index":0,"content_index":0,"transcript":"Good practice."}
                """, true);
        await(() -> !speaker.devices.isEmpty() && speaker.devices.getFirst().written().length == pcm.length);
        var device = speaker.devices.getFirst();
        assertArrayEquals(pcm, device.written());
        socket.text(done("coach_follow_up", "completed", key), true);
        device.playBufferedFrames();
        await(() -> session.workspace().canSend());
    }

    private void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertTrue(condition.getAsBoolean(), "Expected synthetic audio state did not arrive");
    }

    @ParameterizedTest
    @EnumSource(value = Failure.class, names = {"ITEM_ACK_TIMEOUT", "SESSION_LIMIT"})
    void discardsWorkspaceBatchIfADeadlineExpiresDuringExecution(Failure failure) throws Exception {
        connectWorkspace();
        if (failure == Failure.SESSION_LIMIT) {
            now.addAndGet(RealtimeSession.MAX_SESSION_TIME.toNanos() - 1);
        }
        var key = startTurn("expiring");
        socket.text(done("expiring", "completed", key, call("count", "incrementCounter", "{\"delta\":5}"),
                call("late_preview", "previewWorkspaceTheme", "{\"theme\":\"ocean\"}"),
                call("late_widget", SET_WIDGET, ADD_COUNT)), true);
        if (failure == Failure.ITEM_ACK_TIMEOUT) {
            now.addAndGet(RealtimeSession.TOOL_OUTPUT_TIMEOUT.toNanos() - 1);
        }

        // Both entry checks see a valid sample. The clock expires during execution, before any timer fires.
        var entryChecks = new AtomicInteger(2);
        clock = () -> {
            long sample = now.get();
            if (entryChecks.decrementAndGet() == 0) {
                now.incrementAndGet();
            }
            return sample;
        };
        int writes = socket.writes.size();
        workspaceTasks.removeFirst().run();

        assertEquals(ToyWorkspace.DEFAULT, session.workspace().toy());
        assertSame(WorkspaceAppearance.DEFAULT, session.appearance());
        assertSame(UiMutationState.INITIAL, layout.state());
        assertTrue(layout.audit().isEmpty());
        assertFalse(socket.writes.stream().skip(writes).anyMatch(write -> write.contains("\"function_call_output\"")));
        if (failure == Failure.SESSION_LIMIT) {
            assertEquals(State.CLOSING, session.status().state());
            socket.peerClose(WebSocket.NORMAL_CLOSURE, "");
            assertEquals(new RealtimeSession.Status(State.ERROR, failure), session.status());
        } else {
            assertFailure(failure);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Failure.class, names = {"ITEM_ACK_TIMEOUT", "SESSION_LIMIT"})
    void stopsStartingWidgetChangesWhenADeadlineExpiresDuringRendering(Failure failure) throws Exception {
        connectWorkspace();
        if (failure == Failure.SESSION_LIMIT) {
            now.addAndGet(RealtimeSession.MAX_SESSION_TIME.toNanos() - 1);
        }
        var key = startTurn("two_widgets");
        socket.text(done("two_widgets", "completed", key, call("first", SET_WIDGET, ADD_COUNT),
                call("second", SET_WIDGET, "{\"widget\":\"input-transcription\",\"action\":\"add\"}")), true);
        if (failure == Failure.ITEM_ACK_TIMEOUT) {
            now.addAndGet(RealtimeSession.TOOL_OUTPUT_TIMEOUT.toNanos() - 1);
        }
        // Let the first view update begin before the limit and use the remaining time.
        renderLayout = () -> now.incrementAndGet();
        workspaceTasks.removeFirst().run();

        assertEquals(Set.of(Widget.TURN_COUNT), layout.state().widgets());
        assertEquals(1, layout.audit().size());
        assertEquals(Widget.TURN_COUNT, layout.audit().getFirst().widget());
        assertFalse(socket.writes.stream().anyMatch(write -> write.contains("\"function_call_output\"")));
        if (failure == Failure.SESSION_LIMIT) {
            assertEquals(State.CLOSING, session.status().state());
            socket.peerClose(WebSocket.NORMAL_CLOSURE, "");
            assertEquals(new RealtimeSession.Status(State.ERROR, failure), session.status());
        } else {
            assertFailure(failure);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancel", "disconnect", "rejection", "timeout"})
    void dropsTransientPreviewButKeepsCommittedThemeWhenTheToolExchangeEndsEarly(String ending) throws Exception {
        connectWorkspace();
        var key = startTurn("preview");
        socket.text(done("preview", "completed", key,
                call("apply", "applyWorkspaceTheme", "{\"theme\":\"ocean\"}"),
                call("preview", "previewWorkspaceTheme", "{\"theme\":\"default\"}")), true);
        workspaceTasks.removeFirst().run();
        assertSame(BuiltIn.DEFAULT, session.appearance().preview());
        var output = lastWrite();
        switch (ending) {
            case "cancel" -> session.cancelTurn();
            case "disconnect" -> session.disconnect();
            case "rejection" -> rejectOutput(output);
            case "timeout" -> latestDeadline.completeExceptionally(new TimeoutException());
            default -> throw new AssertionError(ending);
        }
        assertNull(session.appearance().preview());
        assertSame(BuiltIn.OCEAN.tokens(), session.appearance().displayed());
        if ("cancel".equals(ending)) {
            int writes = socket.writes.size();
            acknowledge(output);
            assertEquals(writes, socket.writes.size());
            assertTrue(session.workspace().canSend());
        }
    }

    @Test
    void keepsACompletedTurnsPreviewWhenALaterTurnIsCancelled() throws Exception {
        connectWorkspace();
        var key = startTurn("preview");
        socket.text(done("preview", "completed", key,
                call("preview", "previewWorkspaceTheme", "{\"theme\":\"ocean\"}")), true);
        workspaceTasks.removeFirst().run();
        acknowledge(lastWrite());
        socket.text(done("preview_follow_up", "completed", requestKey(lastWrite())), true);
        assertSame(BuiltIn.OCEAN, session.appearance().preview());

        startTurn("later");
        session.cancelTurn();
        assertSame(BuiltIn.OCEAN, session.appearance().preview());
    }

    @ParameterizedTest
    @ValueSource(strings = {"recreate", "query", "repeat"})
    void cancelsOnlyAPreviewCreatedByTheTurnThatIsStillSendingOutputs(String operation) throws Exception {
        connectWorkspace();
        var key = startTurn("first");
        socket.text(done("first", "completed", key,
                call("apply", "applyWorkspaceTheme", "{\"theme\":\"ocean\"}"),
                call("preview", "previewWorkspaceTheme", "{\"theme\":\"default\"}")), true);
        workspaceTasks.removeFirst().run();
        acknowledge(lastWrite());
        acknowledge(lastWrite());
        socket.text(done("first_follow_up", "completed", requestKey(lastWrite())), true);
        var initial = session.appearance();
        assertSame(BuiltIn.DEFAULT, initial.preview());
        assertSame(BuiltIn.OCEAN.tokens(), initial.committed());
        assertSame(BuiltIn.DEFAULT.tokens(), initial.previous());

        key = startTurn("second");
        var preview = call("second_preview", "previewWorkspaceTheme", "{\"theme\":\"default\"}");
        socket.text(switch (operation) {
            case "recreate" -> done("second", "completed", key,
                    call("discard", "undoWorkspaceTheme", "{}"), preview);
            case "query" -> done("second", "completed", key, call("query", "queryWorkspaceTheme", "{}"));
            case "repeat" -> done("second", "completed", key, preview);
            default -> throw new AssertionError(operation);
        }, true);
        workspaceTasks.removeFirst().run();
        assertEquals(initial, session.appearance());
        var output = lastWrite();
        assertEquals("function_call_output", output.at("/item/type").textValue());
        assertTrue(json.readTree(output.at("/item/output").textValue()).path("ok").booleanValue());

        session.cancelTurn();

        assertEquals("recreate".equals(operation) ? initial.discardPreview() : initial, session.appearance());
        int writes = socket.writes.size();
        acknowledge(output);
        assertEquals(writes, socket.writes.size());
        assertTrue(session.workspace().canSend());
    }

    private SessionSettings workspaceSettings() {
        var defaults = SessionSettings.DEFAULT;
        return new SessionSettings(defaults.model(), defaults.voice(), defaults.mode(), defaults.instructions(),
                defaults.turnDetection(), ToolPreset.TOY_WORKSPACE);
    }

    private void openWorkspaceSession() {
        openSession(workspaceSettings());
    }

    private void openSession(SessionSettings settings) {
        session.disconnect();
        socket.peerClose(WebSocket.NORMAL_CLOSURE, "");
        assertTrue(session.configure(settings, State.DISCONNECTED));
        session.connect(RealtimeSession.DEFAULT_MODEL);
        socket = transport.attempts.getLast();
        socket.opened();
        socket.created();
        socket.textWrite.complete(socket);
    }

    private void connectWorkspace() {
        openWorkspaceSession();
        socket.updated(workspaceSettings(), null);
        assertEquals(State.READY, session.status().state());
    }

    @Test
    void sendsOrderedOutputsThenOneTextFollowUpAfterBothWriteAndAcknowledgment() throws Exception {
        var initialKey = startTurn("primary");
        int beforeTools = socket.writes.size();
        socket.text("""
                {"type":"response.function_call_arguments.delta","response_id":"primary",
                 "call_id":"call_a","delta":"ignored fragment"}
                """, true);
        signal("primary", "call_a");
        assertEquals(beforeTools, socket.writes.size());

        var blockedWrite = new CompletableFuture<WebSocket>();
        socket.nextTurnWrite = blockedWrite;
        var first = call("call_a", COUNTER, ARGUMENTS);
        var second = call("call_b", COUNTER, "{\"current\":100,\"delta\":-10}");
        var prefix = message("Result follows.");
        var terminal = done("primary", "completed", initialKey, prefix, first, second, first);
        socket.text(terminal.substring(0, terminal.length() / 2), false);
        assertEquals(beforeTools, socket.writes.size());
        socket.text(terminal.substring(terminal.length() / 2), true);
        socket.text(terminal, true);
        var firstOutput = lastWrite();
        assertOutput(firstOutput, "call_a", "{\"ok\":true,\"value\":42}");
        ObjectNode wrongAck = firstOutput.path("item").deepCopy();
        wrongAck.put("call_id", "call_b");
        socket.text(added(wrongAck), true);
        acknowledge(firstOutput);
        acknowledge(firstOutput);
        assertEquals(beforeTools + 1, socket.writes.size());
        assertFalse(session.workspace().canSend());
        blockedWrite.complete(socket);

        var secondOutput = lastWrite();
        assertOutput(secondOutput, "call_b", "{\"ok\":true,\"value\":90}");
        assertEquals(beforeTools + 2, socket.writes.size());
        acknowledge(firstOutput);
        assertEquals(beforeTools + 2, socket.writes.size());
        acknowledge(secondOutput);
        var continuation = lastWrite();
        assertEquals("response.create", continuation.path("type").textValue());
        assertEquals("text", continuation.at("/response/output_modalities/0").textValue());
        assertEquals("none", continuation.at("/response/tool_choice").textValue());
        var followUpKey = requestKey(continuation);
        assertNotEquals(initialKey, followUpKey);
        acknowledge(secondOutput);
        assertEquals(beforeTools + 3, socket.writes.size());
        responseCreated("stale", initialKey);
        socket.text(done("stale", "completed", initialKey, message("Stale reply")), true);
        assertFalse(session.workspace().canSend());
        responseCreated("continuation", followUpKey);
        socket.text(done("continuation", "completed", followUpKey, message("42 and 90.")), true);
        assertEquals(1, session.workspace().turns().size());
        assertEquals("Result follows.\n42 and 90.", session.workspace().turns().getFirst().output());
        assertEquals(TurnState.COMPLETED, session.workspace().turns().getFirst().state());
        assertTrue(session.workspace().canSend());
        assertFalse(session.inspectedEvents().stream().anyMatch(entry ->
                entry.jsonDetail().contains("\"call_a\"") || entry.jsonDetail().contains(COUNTER)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "[]", "{\"current\":5}", "{\"current\":\"5\",\"delta\":1}",
            "{\"current\":5.0,\"delta\":1}", "{\"current\":101,\"delta\":1}", "{\"current\":40,\"delta\":11}",
            "{\"current\":5,\"delta\":1,\"extra\":\"synthetic-private\"}",
            "{\"current\":5,\"current\":6,\"delta\":1}", "{\"current\":5,\"delta\":1} {}",
            "{\"current\":99999999999999999999999,\"delta\":1}"})
    void malformedArgumentsReturnOnlyAFixedError(String raw) throws Exception {
        assertCallError(call("bad_args", COUNTER, raw), "bad_args", "invalid_arguments");
    }

    @Test
    void rejectsOversizedArgumentsAndUnknownToolsAndReturnsSafeCalculationErrors() throws Exception {
        assertCallError(call("oversized", COUNTER, ARGUMENTS + " ".repeat(1024)), "oversized", "invalid_arguments");
        assertCallError(call("unknown", "synthetic_private_name", ARGUMENTS), "unknown", "unknown_tool");
        assertCallError(call("range", COUNTER, "{\"current\":100,\"delta\":1}"), "range", "counter_out_of_range");
        assertCallError(call("partial", COUNTER, ARGUMENTS).put("status", "incomplete"),
                "partial", "incomplete_call");
    }

    @Test
    void refusesInvalidCallIdsAndPreflightsTheWholeBatchBeforeWriting() throws Exception {
        var key = startTurn("reply");
        int writes = socket.writes.size();
        socket.text(done("reply", "completed", key, call("valid", COUNTER, ARGUMENTS),
                call("contains whitespace", COUNTER, ARGUMENTS)), true);
        assertEquals(writes, socket.writes.size());
        assertFailure(Failure.PROTOCOL);
    }

    @Test
    void deduplicatesCallIdsAcrossResponsesAndDoesNotContinueOnAReplay() throws Exception {
        var firstKey = startTurn("first");
        var call = call("replayed", COUNTER, ARGUMENTS);
        socket.text(done("first", "completed", firstKey, call), true);
        acknowledge(lastWrite());
        socket.text(done("follow_up", "completed", requestKey(lastWrite())), true);

        var secondKey = startTurn("second");
        int writes = socket.writes.size();
        socket.text(done("first", "completed", firstKey, call), true);
        socket.text(done("second", "completed", secondKey, call), true);
        assertEquals(writes, socket.writes.size());
        assertTrue(session.workspace().canSend());
    }

    @Test
    void refusesCallsInTheToolDisabledFollowUp() throws Exception {
        var key = startTurn("reply");
        socket.text(done("reply", "completed", key, call("valid", COUNTER, ARGUMENTS)), true);
        acknowledge(lastWrite());
        var followUpKey = requestKey(lastWrite());
        int writes = socket.writes.size();
        socket.text(done("follow_up", "completed", followUpKey, call("unexpected", COUNTER, ARGUMENTS)), true);
        assertEquals(writes, socket.writes.size());
        assertFailure(Failure.PROTOCOL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancelled", "failed", "incomplete"})
    void ignoresFunctionItemsFromUnsuccessfulResponses(String status) throws Exception {
        var key = startTurn("reply");
        signal("reply", "unfinished");
        int writes = socket.writes.size();
        socket.text(done("reply", status, key, call("unfinished", COUNTER, ARGUMENTS)), true);
        assertEquals(writes, socket.writes.size());
        assertTrue(session.workspace().canSend());
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancelled", "failed", "incomplete", "completed"})
    void cancelledTurnNeverRunsCallsEvenIfTheProviderCompletesBeforeCancel(String status) throws Exception {
        var key = startTurn("reply");
        var call = call("cancel_me", COUNTER, ARGUMENTS);
        socket.text(done("unrelated", "completed", null, call), true);
        signal("reply", "cancel_me");
        session.cancelText();
        assertEquals("response.cancel", lastWrite().path("type").textValue());
        int writes = socket.writes.size();
        socket.text(done("reply", status, key, call), true);
        assertEquals(writes, socket.writes.size());
        assertTrue(session.workspace().canSend());
    }

    @ParameterizedTest
    @CsvSource({"true, false", "false, false", "false, true"})
    void waitsForInFlightToolOutputAfterCancellation(boolean writeBeforeCancel, boolean acknowledgeBeforeWrite)
            throws Exception {
        var key = startTurn("reply");
        var blockedWrite = new CompletableFuture<WebSocket>();
        socket.nextTurnWrite = blockedWrite;
        socket.text(done("reply", "completed", key, call("a", COUNTER, ARGUMENTS), call("b", COUNTER, ARGUMENTS)), true);
        var output = lastWrite();
        int writes = socket.writes.size();
        if (writeBeforeCancel) {
            blockedWrite.complete(socket);
        }
        session.cancelTurn();
        assertFalse(session.workspace().canSend());
        ObjectNode unrelated = output.path("item").deepCopy();
        unrelated.put("call_id", "b");
        socket.text(added(unrelated), true);
        assertFalse(session.sendText("Another turn before settlement"));
        if (acknowledgeBeforeWrite) {
            acknowledge(output);
            assertFalse(session.workspace().canSend());
            blockedWrite.complete(socket);
        } else {
            blockedWrite.complete(socket);
            assertFalse(session.workspace().canSend());
            acknowledge(output);
        }
        acknowledge(output);
        assertEquals(writes, socket.writes.size());
        assertEquals(TurnState.CANCELLED, session.workspace().turns().getFirst().state());
        assertTrue(session.workspace().canSend());
    }

    @Test
    void rejectsLateToolOutputErrorAfterCancellation() throws Exception {
        var key = startTurn("reply");
        socket.text(done("reply", "completed", key, call("rejected", COUNTER, ARGUMENTS)), true);
        var output = lastWrite();
        int writes = socket.writes.size();
        session.cancelTurn();
        rejectOutput(output);
        assertFailure(Failure.PROVIDER);
        acknowledge(output);
        assertEquals(writes, socket.writes.size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void timesOutUnacknowledgedToolOutputAfterCancellation(boolean deliverTimer) throws Exception {
        var key = startTurn("reply");
        socket.text(done("reply", "completed", key, call("timeout", COUNTER, ARGUMENTS)), true);
        var output = lastWrite();
        var deadline = latestDeadline;
        int writes = socket.writes.size();
        session.cancelTurn();
        assertSame(deadline, latestDeadline);
        if (deliverTimer) {
            deadline.completeExceptionally(new TimeoutException());
        } else {
            now.addAndGet(RealtimeSession.TOOL_OUTPUT_TIMEOUT.toNanos());
            acknowledge(output);
        }
        assertFailure(Failure.ITEM_ACK_TIMEOUT);
        assertEquals(writes, socket.writes.size());
    }

    @Test
    void failsACancelledTurnIfTheAcknowledgedToolOutputWriteFails() throws Exception {
        var key = startTurn("reply");
        var blockedWrite = new CompletableFuture<WebSocket>();
        socket.nextTurnWrite = blockedWrite;
        socket.text(done("reply", "completed", key, call("failed", COUNTER, ARGUMENTS)), true);
        var output = lastWrite();
        int writes = socket.writes.size();
        session.cancelTurn();
        acknowledge(output);
        assertFalse(session.workspace().canSend());
        blockedWrite.completeExceptionally(new IOException("synthetic private detail"));
        assertFailure(Failure.CONNECTION);
        assertEquals(writes, socket.writes.size());
    }

    @Test
    void disconnectAndReconnectIgnoreOldOutputCallbacks() throws Exception {
        var key = startTurn("reply");
        socket.text(done("reply", "completed", key, call("a", COUNTER, ARGUMENTS)), true);
        var output = lastWrite();
        int writes = socket.writes.size();
        session.disconnect();
        socket.peerClose(WebSocket.NORMAL_CLOSURE, "");
        acknowledge(output);
        assertEquals(writes, socket.writes.size());
        connect();
        startTurn("fresh");
        socket.text(done("fresh", "completed", null, call("a", COUNTER, ARGUMENTS)), true);
        assertOutput(lastWrite(), "a", "{\"ok\":true,\"value\":42}");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void requiresOutputsToBeAcknowledgedWithinTheDeadline(boolean deliverTimer) throws Exception {
        var key = startTurn("reply");
        socket.text(done("reply", "completed", key, call("timeout", COUNTER, ARGUMENTS)), true);
        var output = lastWrite();
        int writes = socket.writes.size();
        if (deliverTimer) {
            latestDeadline.completeExceptionally(new TimeoutException());
        } else {
            now.addAndGet(RealtimeSession.TOOL_OUTPUT_TIMEOUT.toNanos());
            acknowledge(output);
        }
        assertEquals(writes, socket.writes.size());
        assertFailure(Failure.ITEM_ACK_TIMEOUT);
    }

    @Test
    void stopsAfterACorrelatedProviderRejectionOrFailedSocketWrite() throws Exception {
        var key = startTurn("reply");
        socket.text(done("reply", "completed", key, call("rejected", COUNTER, ARGUMENTS)), true);
        var output = lastWrite();
        rejectOutput(output);
        assertFailure(Failure.PROVIDER);
        int writes = socket.writes.size();
        acknowledge(output);
        assertEquals(writes, socket.writes.size());

        connect();
        key = startTurn("fresh");
        socket.nextTurnWrite = CompletableFuture.failedFuture(new IOException("synthetic private detail"));
        socket.text(done("fresh", "completed", key, call("failed", COUNTER, ARGUMENTS)), true);
        assertFailure(Failure.CONNECTION);
    }

    @Test
    void countsSignalsAndTerminalOnlyCallsTogetherAndNeverWritesAnOverBudgetBatch() throws Exception {
        var key = startTurn("reply");
        for (int index = 1; index < RealtimeSession.MAX_TOOL_CALLS; index++) {
            signal("other_response", "call_" + index);
        }
        signal("reply", "credited");
        socket.text(done("reply", "completed", key, call("credited", COUNTER, ARGUMENTS)), true);
        assertOutput(lastWrite(), "credited", "{\"ok\":true,\"value\":42}");
        acknowledge(lastWrite());
        socket.text(done("follow_up", "completed", requestKey(lastWrite())), true);
        var nextKey = startTurn("next");
        int writes = socket.writes.size();
        socket.text(done("next", "completed", nextKey, call("uncounted", COUNTER, ARGUMENTS)), true);
        assertEquals(State.CLOSING, session.status().state());
        assertEquals(List.of(SessionProtocol.CANCEL_RESPONSE.message()), socket.writes.subList(writes, socket.writes.size()));
        socket.peerClose(WebSocket.NORMAL_CLOSURE, "");
        assertEquals(Failure.TOOL_LIMIT, session.status().failure());
    }

    @Test
    void doesNotSubmitAnyOutputsWhenOnlyPartOfTheBatchFitsTheSessionBudget() throws Exception {
        var key = startTurn("reply");
        for (int index = 1; index < RealtimeSession.MAX_TOOL_CALLS; index++) {
            signal("other_response", "call_" + index);
        }
        int writes = socket.writes.size();
        socket.text(done("reply", "completed", key, call("fits", COUNTER, ARGUMENTS),
                call("exceeds", COUNTER, ARGUMENTS)), true);
        assertEquals(State.CLOSING, session.status().state());
        assertEquals(List.of(SessionProtocol.CANCEL_RESPONSE.message()), socket.writes.subList(writes, socket.writes.size()));
        socket.peerClose(WebSocket.NORMAL_CLOSURE, "");
        assertEquals(Failure.TOOL_LIMIT, session.status().failure());
    }

    private void assertCallError(JsonNode call, String callId, String code) throws Exception {
        var key = startTurn("first_" + callId);
        socket.text(done("first_" + callId, "completed", key, call), true);
        var output = lastWrite();
        assertOutput(output, callId, "{\"ok\":false,\"error\":\"" + code + "\"}");
        acknowledge(output);
        socket.text(done("follow_" + callId, "completed", requestKey(lastWrite())), true);
        assertTrue(session.workspace().canSend());
    }

    private void assertOutput(JsonNode event, String callId, String result) throws Exception {
        assertEquals("conversation.item.create", event.path("type").textValue());
        assertEquals("function_call_output", event.at("/item/type").textValue());
        assertEquals(callId, event.at("/item/call_id").textValue());
        assertTrue(event.at("/item/output").isTextual());
        assertEquals(json.readTree(result), json.readTree(event.at("/item/output").textValue()));
    }

    private String startTurn(String responseId) throws Exception {
        assertTrue(session.sendText("Use the demo counter."));
        acknowledge(lastWrite());
        var key = requestKey(lastWrite());
        responseCreated(responseId, key);
        return key;
    }

    private void responseCreated(String responseId, String key) {
        socket.text("""
                {"type":"response.created","response":{"id":"%s","metadata":{"rvl_turn":"%s"}}}
                """.formatted(responseId, key), true);
    }

    private void signal(String responseId, String callId) {
        socket.text("""
                {"type":"response.function_call_arguments.done","response_id":"%s","call_id":"%s",
                 "name":"untrusted_early_name","arguments":"untrusted early arguments"}
                """.formatted(responseId, callId), true);
    }

    private String done(String responseId, String status, String key, JsonNode... output) {
        var event = json.createObjectNode().put("type", "response.done");
        var response = event.putObject("response").put("id", responseId).put("status", status);
        if (key != null) {
            response.putObject("metadata").put("rvl_turn", key);
        }
        response.putArray("output").addAll(List.of(output));
        return event.toString();
    }

    private ObjectNode call(String callId, String name, String arguments) {
        return json.createObjectNode().put("type", "function_call").put("status", "completed")
                .put("call_id", callId).put("name", name).put("arguments", arguments);
    }

    private JsonNode message(String text) {
        var item = json.createObjectNode().put("type", "message").put("role", "assistant");
        item.putArray("content").addObject().put("type", "output_text").put("text", text);
        return item;
    }

    private void acknowledge(JsonNode command) {
        socket.text(added(command.path("item")), true);
    }

    private void rejectOutput(JsonNode command) {
        var error = json.createObjectNode().put("type", "error");
        error.putObject("error").put("event_id", command.path("event_id").textValue())
                .put("message", "synthetic private detail");
        socket.text(error.toString(), true);
    }

    private String added(JsonNode item) {
        var event = json.createObjectNode().put("type", "conversation.item.added");
        event.set("item", item);
        return event.toString();
    }

    private String requestKey(JsonNode command) {
        return command.at("/response/metadata/rvl_turn").textValue();
    }

    private JsonNode lastWrite() throws Exception {
        return json.readTree(socket.writes.getLast());
    }

    private void assertFailure(Failure failure) {
        assertEquals(new RealtimeSession.Status(State.ERROR, failure), session.status());
        assertTrue(socket.aborted);
        assertFalse(session.workspace().canSend());
    }
}
