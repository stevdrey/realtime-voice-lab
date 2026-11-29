package io.github.stevdrey.realtimevoicelab.ui.mutation;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Batch;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.SetWidgetPresence;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Widget;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry.Result;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry.Status;

/** Owns reversible layout transactions and a bounded audit for one workspace. */
public final class UiMutationHistory {
    static final int UNDO_LIMIT = 16;
    static final int AUDIT_LIMIT = 8;

    private final UiMutationRegistry registry = new UiMutationRegistry();
    private final Consumer<UiMutationState> render;
    private final ArrayDeque<UiMutationState> undo = new ArrayDeque<>();
    private final ArrayDeque<AuditEntry> audit = new ArrayDeque<>();
    private volatile UiMutationState state = UiMutationState.INITIAL;

    /** The owner serializes writes and audit reads on its render thread. State snapshots can be read from any thread. */
    public UiMutationHistory(Consumer<UiMutationState> render) {
        this.render = Objects.requireNonNull(render);
    }

    public UiMutationState state() {
        return state;
    }

    public Result apply(Batch batch, Origin origin) {
        var result = registry.evaluate(state, batch);
        if (batch.operations().size() == 1 && batch.operations().getFirst() instanceof SetWidgetPresence presence) {
            var action = presence.present() ? Action.ADD_WIDGET : Action.REMOVE_WIDGET;
            return finish(result, origin, action, registry.registeredWidget(presence.componentId()));
        }
        return finish(result, origin, Action.CHANGE_LAYOUT, null);
    }

    public void recordInvalidWidgetRequest() {
        addAudit(Origin.TOOL, Action.WIDGET_REQUEST, null, Status.INVALID_WIDGET_REQUEST);
    }

    public boolean canUndo() {
        return !undo.isEmpty();
    }

    public boolean canReset() {
        return !state.equals(UiMutationState.INITIAL.atVersion(state.version()));
    }

    public Result undo() {
        return finish(restore(undo.peekLast()), Origin.OPERATOR, Action.UNDO, null);
    }

    public Result reset() {
        return finish(restore(UiMutationState.INITIAL), Origin.OPERATOR, Action.RESET, null);
    }

    /** Newest first. Entries contain only typed operation metadata and the current local revision. */
    public List<AuditEntry> audit() {
        return List.copyOf(audit.reversed());
    }

    private Result restore(UiMutationState target) {
        if (target == null || target.atVersion(state.version()).equals(state)) {
            return new Result(Status.UNCHANGED, state);
        }
        if (state.version() == Long.MAX_VALUE) {
            return new Result(Status.VERSION_EXHAUSTED, state);
        }
        return new Result(Status.APPLIED, target.atVersion(state.version() + 1));
    }

    private Result finish(Result result, Origin origin, Action action, Widget widget) {
        if (result.status() == Status.APPLIED) {
            try {
                render.accept(result.state());
            } catch (RuntimeException failure) {
                try {
                    render.accept(state);
                } catch (RuntimeException rollbackFailure) {
                    if (failure != rollbackFailure) {
                        failure.addSuppressed(rollbackFailure);
                    }
                }
                addAudit(origin, action, widget, Status.VIEW_FAILED);
                throw new ViewUpdateException(failure);
            }
            if (action == Action.UNDO) {
                undo.removeLast();
            } else {
                if (undo.size() == UNDO_LIMIT) {
                    undo.removeFirst();
                }
                undo.addLast(state);
            }
            state = result.state();
        }
        addAudit(origin, action, widget, result.status());
        return result;
    }

    private void addAudit(Origin origin, Action action, Widget widget, Status status) {
        if (audit.size() == AUDIT_LIMIT) {
            audit.removeFirst();
        }
        audit.addLast(new AuditEntry(origin, action, widget, status, state.version()));
    }

    public enum Origin { OPERATOR, TOOL }

    public enum Action { CHANGE_LAYOUT, ADD_WIDGET, REMOVE_WIDGET, UNDO, RESET, WIDGET_REQUEST }

    public record AuditEntry(Origin origin, Action action, Widget widget, Status status, long version) {}

    public static final class ViewUpdateException extends RuntimeException {
        private ViewUpdateException(RuntimeException cause) {
            super("Workspace layout could not be rendered", cause);
        }
    }
}
