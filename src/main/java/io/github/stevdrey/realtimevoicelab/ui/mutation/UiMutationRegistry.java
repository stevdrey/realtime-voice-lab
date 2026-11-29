package io.github.stevdrey.realtimevoicelab.ui.mutation;

import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;

import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Batch;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.MoveTranscript;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Property;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.ResizeControl;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.SetPanelVisibility;

/** Allowlisted logical components and pure, version-checked layout transitions. */
public final class UiMutationRegistry {
    public static final String TRANSCRIPT = "transcript";
    public static final String MESSAGE_INPUT = "message-input";
    public static final String TOY_WORKSPACE = "toy-workspace";

    private static final Map<String, Property> ALLOWED_PROPERTIES = Map.of(
            TRANSCRIPT, Property.TRANSCRIPT_POSITION,
            MESSAGE_INPUT, Property.CONTROL_SIZE,
            TOY_WORKSPACE, Property.PANEL_VISIBILITY);

    // State slots and duplicate detection use property keys, so registered property values must be unique.
    static {
        if (EnumSet.copyOf(ALLOWED_PROPERTIES.values()).size() != ALLOWED_PROPERTIES.size()) {
            throw new IllegalStateException("Each registered mutation property must map to exactly one component");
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
        var assigned = EnumSet.noneOf(Property.class);
        for (UiMutation operation : batch.operations()) {
            var allowed = ALLOWED_PROPERTIES.get(operation.componentId());
            if (allowed == null) {
                return new Result(Status.UNKNOWN_COMPONENT, current);
            }
            if (allowed != operation.property()) {
                return new Result(Status.PROPERTY_NOT_ALLOWED, current);
            }
            if (!assigned.add(allowed)) {
                return new Result(Status.DUPLICATE_PROPERTY, current);
            }

            switch (operation) {
                case MoveTranscript move -> transcriptPosition = move.position();
                case ResizeControl resize -> messageInputSize = resize.size();
                case SetPanelVisibility visibility -> toyPanelVisibility = visibility.visibility();
            }
        }

        if (transcriptPosition == current.transcriptPosition() && messageInputSize == current.messageInputSize()
                && toyPanelVisibility == current.toyPanelVisibility()) {
            return new Result(Status.UNCHANGED, current);
        }
        if (current.version() == Long.MAX_VALUE) {
            return new Result(Status.VERSION_EXHAUSTED, current);
        }
        var next = new UiMutationState(current.version() + 1, transcriptPosition, messageInputSize, toyPanelVisibility);
        return new Result(Status.APPLIED, next);
    }

    public record Result(Status status, UiMutationState state) {}

    public enum Status {
        APPLIED, UNCHANGED, STALE_VERSION, UNKNOWN_COMPONENT, PROPERTY_NOT_ALLOWED, DUPLICATE_PROPERTY,
        VERSION_EXHAUSTED
    }
}
