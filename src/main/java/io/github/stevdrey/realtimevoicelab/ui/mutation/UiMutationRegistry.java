package io.github.stevdrey.realtimevoicelab.ui.mutation;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;

import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Batch;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.MoveTranscript;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Property;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.ResizeControl;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.SetPanelVisibility;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.SetWidgetPresence;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Widget;

/** Allowlisted logical components and pure, version-checked layout transitions. */
public final class UiMutationRegistry {
    public static final String TRANSCRIPT = "transcript";
    public static final String MESSAGE_INPUT = "message-input";
    public static final String TOY_WORKSPACE = "toy-workspace";

    private static final Map<String, Widget> WIDGETS = Map.of(Widget.TURN_COUNT.id(), Widget.TURN_COUNT,
            Widget.INPUT_TRANSCRIPTION.id(), Widget.INPUT_TRANSCRIPTION);
    private static final Map<String, Property> ALLOWED_PROPERTIES = Map.of(TRANSCRIPT, Property.TRANSCRIPT_POSITION,
            MESSAGE_INPUT, Property.CONTROL_SIZE, TOY_WORKSPACE, Property.PANEL_VISIBILITY,
            Widget.TURN_COUNT.id(), Property.WIDGET_PRESENCE, Widget.INPUT_TRANSCRIPTION.id(), Property.WIDGET_PRESENCE);

    // Scalar state slots must map to exactly one component. Widgets share WIDGET_PRESENCE by design.
    static {
        var scalar = ALLOWED_PROPERTIES.values().stream().filter(property -> property != Property.WIDGET_PRESENCE)
                .toList();
        if (EnumSet.copyOf(scalar).size() != scalar.size()) {
            throw new IllegalStateException("Each scalar mutation property must map to exactly one component");
        }
    }

    public Map<String, Property> allowedProperties() {
        return ALLOWED_PROPERTIES;
    }

    /** Evaluate against the owner's current snapshot. The owner serializes evaluation and commit. */
    public Result evaluate(UiMutationState current, Batch batch) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(batch, "batch");
        if (batch.expectedVersion() != current.version()) {
            return new Result(Status.STALE_VERSION, current);
        }

        var transcriptPosition = current.transcriptPosition();
        var messageInputSize = current.messageInputSize();
        var toyPanelVisibility = current.toyPanelVisibility();
        var widgets = EnumSet.noneOf(Widget.class);
        widgets.addAll(current.widgets());
        var assigned = new HashSet<String>();
        for (UiMutation operation : batch.operations()) {
            var allowed = ALLOWED_PROPERTIES.get(operation.componentId());
            if (allowed == null) {
                return new Result(Status.UNKNOWN_COMPONENT, current);
            }
            if (allowed != operation.property()) {
                return new Result(Status.PROPERTY_NOT_ALLOWED, current);
            }
            if (!assigned.add(operation.componentId())) {
                return new Result(allowed == Property.WIDGET_PRESENCE ? Status.DUPLICATE_WIDGET
                        : Status.DUPLICATE_PROPERTY, current);
            }

            switch (operation) {
                case MoveTranscript move -> transcriptPosition = move.position();
                case ResizeControl resize -> messageInputSize = resize.size();
                case SetPanelVisibility visibility -> toyPanelVisibility = visibility.visibility();
                case SetWidgetPresence presence -> {
                    var widget = registeredWidget(presence.componentId());
                    if (presence.present()) {
                        if (!widgets.add(widget)) {
                            return new Result(Status.DUPLICATE_WIDGET, current);
                        }
                    } else {
                        widgets.remove(widget);
                    }
                }
            }
        }

        if (transcriptPosition == current.transcriptPosition() && messageInputSize == current.messageInputSize()
                && toyPanelVisibility == current.toyPanelVisibility() && widgets.equals(current.widgets())) {
            return new Result(Status.UNCHANGED, current);
        }
        if (current.version() == Long.MAX_VALUE) {
            return new Result(Status.VERSION_EXHAUSTED, current);
        }
        var next = new UiMutationState(current.version() + 1, transcriptPosition, messageInputSize, toyPanelVisibility,
                widgets);
        return new Result(Status.APPLIED, next);
    }

    Widget registeredWidget(String id) {
        return WIDGETS.get(id);
    }

    public record Result(Status status, UiMutationState state) {}

    public enum Status {
        APPLIED, UNCHANGED, STALE_VERSION, UNKNOWN_COMPONENT, PROPERTY_NOT_ALLOWED, DUPLICATE_PROPERTY,
        DUPLICATE_WIDGET, VERSION_EXHAUSTED, INVALID_WIDGET_REQUEST, VIEW_FAILED
    }
}
