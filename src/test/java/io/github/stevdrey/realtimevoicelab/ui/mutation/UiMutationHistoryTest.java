package io.github.stevdrey.realtimevoicelab.ui.mutation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Batch;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.MoveTranscript;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.SetWidgetPresence;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.TranscriptPosition;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Widget;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationHistory.Action;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationHistory.Origin;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry.Status;

class UiMutationHistoryTest {
    @Test
    void resetAndUndoRestoreContentAtFreshRevisions() {
        var history = new UiMutationHistory(state -> {});
        var add = new SetWidgetPresence(Widget.TURN_COUNT.id(), true);
        var move = new MoveTranscript(UiMutationRegistry.TRANSCRIPT, TranscriptPosition.RIGHT);
        assertEquals(Status.APPLIED, history.apply(new Batch(0, List.of(add, move)), Origin.OPERATOR).status());
        var edited = history.state();
        assertTrue(history.canReset());
        assertEquals(Status.APPLIED, history.reset().status());
        assertEquals(UiMutationState.INITIAL.atVersion(2), history.state());
        assertFalse(history.canReset());
        assertEquals(Status.UNCHANGED, history.reset().status());
        assertEquals(Status.APPLIED, history.undo().status());
        assertEquals(edited.atVersion(3), history.state());
        assertEquals(Status.STALE_VERSION, history.apply(new Batch(1, List.of(add)), Origin.TOOL).status());
        assertEquals(Status.APPLIED, history.undo().status());
        assertEquals(UiMutationState.INITIAL.atVersion(4), history.state());
        assertFalse(history.canUndo());
        assertEquals(Status.UNCHANGED, history.undo().status());
    }

    @Test
    void keepsOnlyTheNewestUndoSnapshotsAndAuditOutcomes() {
        var history = new UiMutationHistory(state -> {});
        var count = UiMutationHistory.UNDO_LIMIT + 3;
        for (int index = 0; index < count; index++) {
            var toggle = new SetWidgetPresence(Widget.TURN_COUNT.id(), index % 2 == 0);
            assertEquals(Status.APPLIED, history.apply(new Batch(index, List.of(toggle)), Origin.OPERATOR).status());
        }
        var audit = history.audit();
        assertEquals(UiMutationHistory.AUDIT_LIMIT, audit.size());
        assertEquals(count, audit.getFirst().version());
        assertEquals(count - audit.size() + 1, audit.getLast().version());
        assertThrows(UnsupportedOperationException.class, audit::clear);

        for (int index = 0; index < UiMutationHistory.UNDO_LIMIT; index++) {
            assertEquals(Status.APPLIED, history.undo().status());
        }
        assertFalse(history.canUndo());
        assertEquals(Set.of(Widget.TURN_COUNT), history.state().widgets());
        assertEquals(count + UiMutationHistory.UNDO_LIMIT, history.state().version());
    }

    @Test
    void restoresThePriorViewAndAuditsOnlyFixedMetadataOnFailure() {
        var rendered = new ArrayList<UiMutationState>();
        var fail = new AtomicBoolean(true);
        var history = new UiMutationHistory(state -> {
            rendered.add(state);
            if (fail.getAndSet(false)) {
                throw new IllegalStateException("private-synthetic-render-error");
            }
        });
        var known = new Batch(0, List.of(new SetWidgetPresence(Widget.INPUT_TRANSCRIPTION.id(), true)));
        assertThrows(UiMutationHistory.ViewUpdateException.class, () -> history.apply(known, Origin.TOOL));
        assertSame(UiMutationState.INITIAL, history.state());
        assertEquals(2, rendered.size());
        assertSame(UiMutationState.INITIAL, rendered.getLast());
        assertEquals(Set.of(Widget.INPUT_TRANSCRIPTION), rendered.getFirst().widgets());
        assertFalse(history.canUndo());
        assertEquals(new UiMutationHistory.AuditEntry(Origin.TOOL, Action.ADD_WIDGET, Widget.INPUT_TRANSCRIPTION,
                Status.VIEW_FAILED, 0), history.audit().getFirst());

        var unknown = new Batch(0, List.of(new SetWidgetPresence("private-synthetic-widget", true)));
        assertEquals(Status.UNKNOWN_COMPONENT, history.apply(unknown, Origin.TOOL).status());
        history.recordInvalidWidgetRequest();
        assertEquals(new UiMutationHistory.AuditEntry(Origin.TOOL, Action.WIDGET_REQUEST, null,
                Status.INVALID_WIDGET_REQUEST, 0), history.audit().getFirst());
        assertFalse(history.audit().toString().contains("private-synthetic"));
        assertEquals(Status.APPLIED, history.apply(known, Origin.TOOL).status());
        assertTrue(history.canUndo());
    }
}
