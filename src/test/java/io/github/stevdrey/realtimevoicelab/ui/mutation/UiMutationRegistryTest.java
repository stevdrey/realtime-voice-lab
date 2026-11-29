package io.github.stevdrey.realtimevoicelab.ui.mutation;

import static io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry.MESSAGE_INPUT;
import static io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry.TOY_WORKSPACE;
import static io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry.TRANSCRIPT;
import static io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationState.INITIAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Batch;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.ControlSize;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.MoveTranscript;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.PanelVisibility;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Property;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.ResizeControl;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.SetPanelVisibility;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.SetWidgetPresence;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.TranscriptPosition;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Widget;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry.Status;

class UiMutationRegistryTest {
    private final UiMutationRegistry registry = new UiMutationRegistry();
    private final MoveTranscript moveRight = new MoveTranscript(TRANSCRIPT, TranscriptPosition.RIGHT);

    @Test
    void registersOnlyStableComponentAndPropertyPairs() {
        var properties = registry.allowedProperties();
        assertEquals(Map.of("transcript", Property.TRANSCRIPT_POSITION, "message-input", Property.CONTROL_SIZE,
                "toy-workspace", Property.PANEL_VISIBILITY, "turn-count", Property.WIDGET_PRESENCE,
                "input-transcription", Property.WIDGET_PRESENCE), properties);
        assertThrows(UnsupportedOperationException.class, () -> properties.put("mic-button", Property.CONTROL_SIZE));
    }

    @Test
    void evaluatesAnImmutableBatchAsOneRevision() {
        var operations = new ArrayList<UiMutation>(List.of(moveRight, new ResizeControl(MESSAGE_INPUT, ControlSize.LARGE),
                new SetPanelVisibility(TOY_WORKSPACE, PanelVisibility.HIDDEN)));
        var batch = new Batch(0, operations);
        operations.clear();
        assertThrows(UnsupportedOperationException.class, () -> batch.operations().clear());

        var result = registry.evaluate(INITIAL, batch);

        assertEquals(Status.APPLIED, result.status());
        assertEquals(new UiMutationState(1, TranscriptPosition.RIGHT, ControlSize.LARGE, PanelVisibility.HIDDEN),
                result.state());
        assertEquals(new UiMutationState(0, TranscriptPosition.LEFT, ControlSize.STANDARD, PanelVisibility.WHEN_AVAILABLE),
                INITIAL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "", "Transcript", "#transcript", " transcript ", "mic-button", "cancel-text",
            "connect-button", "-fx-opacity: 0"})
    void rejectsUnknownIdsAndProtectedControlsWithoutPartialChanges(String componentId) {
        var result = registry.evaluate(INITIAL, new Batch(0, List.of(moveRight,
                new ResizeControl(componentId, ControlSize.LARGE))));

        assertEquals(Status.UNKNOWN_COMPONENT, result.status());
        assertSame(INITIAL, result.state());
    }

    @Test
    void rejectsARealComponentWhenItsPropertyIsNotAllowlisted() {
        var result = registry.evaluate(INITIAL, new Batch(0, List.of(moveRight,
                new SetPanelVisibility(TRANSCRIPT, PanelVisibility.HIDDEN))));

        assertEquals(Status.PROPERTY_NOT_ALLOWED, result.status());
        assertSame(INITIAL, result.state());
    }

    @Test
    void rejectsTwoAssignmentsToTheSameProperty() {
        var result = registry.evaluate(INITIAL, new Batch(0,
                List.of(moveRight, new MoveTranscript(TRANSCRIPT, TranscriptPosition.LEFT))));

        assertEquals(Status.DUPLICATE_PROPERTY, result.status());
        assertSame(INITIAL, result.state());
    }

    @Test
    void addsDistinctWidgetsInOneRevisionAndRejectsDuplicateIdsAtomically() {
        var count = new SetWidgetPresence(Widget.TURN_COUNT.id(), true);
        var transcription = new SetWidgetPresence(Widget.INPUT_TRANSCRIPTION.id(), true);
        var removeCount = new SetWidgetPresence(Widget.TURN_COUNT.id(), false);
        var duplicate = registry.evaluate(INITIAL, new Batch(0, List.of(moveRight, count, removeCount)));
        assertEquals(Status.DUPLICATE_WIDGET, duplicate.status());
        assertSame(INITIAL, duplicate.state());

        var added = registry.evaluate(INITIAL, new Batch(0, List.of(count, transcription)));
        assertEquals(Status.APPLIED, added.status());
        assertEquals(1, added.state().version());
        assertEquals(Set.of(Widget.TURN_COUNT, Widget.INPUT_TRANSCRIPTION), added.state().widgets());
        assertThrows(UnsupportedOperationException.class, () -> added.state().widgets().clear());

        var existing = registry.evaluate(added.state(), new Batch(1, List.of(moveRight, count)));
        assertEquals(Status.DUPLICATE_WIDGET, existing.status());
        assertSame(added.state(), existing.state());
        var removed = registry.evaluate(added.state(), new Batch(1, List.of(removeCount)));
        assertEquals(Status.APPLIED, removed.status());
        assertEquals(Set.of(Widget.INPUT_TRANSCRIPTION), removed.state().widgets());
        assertEquals(Status.UNCHANGED, registry.evaluate(removed.state(), new Batch(2, List.of(removeCount))).status());

        var protectedControl = registry.evaluate(added.state(), new Batch(1,
                List.of(removeCount, new SetWidgetPresence("mic-button", false))));
        assertEquals(Status.UNKNOWN_COMPONENT, protectedControl.status());
        assertSame(added.state(), protectedControl.state());
    }

    @Test
    void rejectsStaleAndFutureVersionsEvenWhenTheLayoutHasReturnedToItsDefaults() {
        var originalBatch = new Batch(0, List.of(moveRight));
        var moved = registry.evaluate(INITIAL, originalBatch).state();
        var restored = registry.evaluate(moved,
                new Batch(1, List.of(new MoveTranscript(TRANSCRIPT, TranscriptPosition.LEFT)))).state();
        assertEquals(new UiMutationState(2, TranscriptPosition.LEFT, ControlSize.STANDARD, PanelVisibility.WHEN_AVAILABLE),
                restored);

        var stale = registry.evaluate(restored, originalBatch);
        assertEquals(Status.STALE_VERSION, stale.status());
        assertSame(restored, stale.state());

        var future = registry.evaluate(restored, new Batch(3, List.of(moveRight)));
        assertEquals(Status.STALE_VERSION, future.status());
        assertSame(restored, future.state());
    }

    @Test
    void leavesTheVersionAloneWhenAllValuesAlreadyMatch() {
        var unchanged = registry.evaluate(INITIAL, new Batch(0, List.of(
                new MoveTranscript(TRANSCRIPT, TranscriptPosition.LEFT),
                new SetPanelVisibility(TOY_WORKSPACE, PanelVisibility.WHEN_AVAILABLE))));

        assertEquals(Status.UNCHANGED, unchanged.status());
        assertSame(INITIAL, unchanged.state());
    }

    @Test
    void rejectsMutationBeforeTheVersionCanWrapAround() {
        var last = new UiMutationState(Long.MAX_VALUE, TranscriptPosition.LEFT, ControlSize.STANDARD,
                PanelVisibility.WHEN_AVAILABLE);
        var result = registry.evaluate(last, new Batch(Long.MAX_VALUE, List.of(moveRight)));

        assertEquals(Status.VERSION_EXHAUSTED, result.status());
        assertSame(last, result.state());
    }

    @Test
    void reportsUnchangedRatherThanExhaustedAtTheLastVersion() {
        var last = new UiMutationState(Long.MAX_VALUE, TranscriptPosition.LEFT, ControlSize.STANDARD,
                PanelVisibility.WHEN_AVAILABLE);
        var result = registry.evaluate(last, new Batch(Long.MAX_VALUE,
                List.of(new MoveTranscript(TRANSCRIPT, TranscriptPosition.LEFT))));

        assertEquals(Status.UNCHANGED, result.status());
        assertSame(last, result.state());
    }

    @Test
    void reportsValidationFailuresRatherThanExhaustedAtTheLastVersion() {
        var last = new UiMutationState(Long.MAX_VALUE, TranscriptPosition.LEFT, ControlSize.STANDARD,
                PanelVisibility.WHEN_AVAILABLE);

        var unknown = registry.evaluate(last, new Batch(Long.MAX_VALUE,
                List.of(new ResizeControl("missing", ControlSize.LARGE))));
        assertEquals(Status.UNKNOWN_COMPONENT, unknown.status());
        assertSame(last, unknown.state());

        var mismatched = registry.evaluate(last, new Batch(Long.MAX_VALUE,
                List.of(new SetPanelVisibility(TRANSCRIPT, PanelVisibility.HIDDEN))));
        assertEquals(Status.PROPERTY_NOT_ALLOWED, mismatched.status());
        assertSame(last, mismatched.state());
    }

    @Test
    void rejectsMalformedTypedContracts() {
        assertThrows(IllegalArgumentException.class, () -> new Batch(-1, List.of(moveRight)));
        assertThrows(IllegalArgumentException.class, () -> new Batch(0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Batch(0, Collections.nCopies(4, moveRight)));
        assertThrows(NullPointerException.class, () -> new Batch(0, Collections.singletonList(null)));
        assertThrows(NullPointerException.class, () -> new MoveTranscript(null, TranscriptPosition.RIGHT));
        assertThrows(NullPointerException.class, () -> new ResizeControl(MESSAGE_INPUT, null));
        assertThrows(NullPointerException.class, () -> new SetPanelVisibility(TOY_WORKSPACE, null));
    }
}
