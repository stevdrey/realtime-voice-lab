package io.github.stevdrey.realtimevoicelab.ui.mutation;

import java.util.List;
import java.util.Objects;

/** Declarative layout intent with a stable component ID and a typed value. */
public sealed interface UiMutation permits UiMutation.MoveTranscript, UiMutation.ResizeControl,
        UiMutation.SetPanelVisibility {
    String componentId();

    Property property();

    enum Property {
        TRANSCRIPT_POSITION, CONTROL_SIZE, PANEL_VISIBILITY
    }

    enum TranscriptPosition {
        LEFT, RIGHT
    }

    enum ControlSize {
        STANDARD, LARGE
    }

    enum PanelVisibility {
        WHEN_AVAILABLE, HIDDEN
    }

    record MoveTranscript(String componentId, TranscriptPosition position) implements UiMutation {
        public MoveTranscript {
            Objects.requireNonNull(componentId, "componentId");
            Objects.requireNonNull(position, "position");
        }

        @Override
        public Property property() {
            return Property.TRANSCRIPT_POSITION;
        }
    }

    record ResizeControl(String componentId, ControlSize size) implements UiMutation {
        public ResizeControl {
            Objects.requireNonNull(componentId, "componentId");
            Objects.requireNonNull(size, "size");
        }

        @Override
        public Property property() {
            return Property.CONTROL_SIZE;
        }
    }

    record SetPanelVisibility(String componentId, PanelVisibility visibility) implements UiMutation {
        public SetPanelVisibility {
            Objects.requireNonNull(componentId, "componentId");
            Objects.requireNonNull(visibility, "visibility");
        }

        @Override
        public Property property() {
            return Property.PANEL_VISIBILITY;
        }
    }

    record Batch(long expectedVersion, List<UiMutation> operations) {
        public static final int MAX_OPERATIONS = 3;

        public Batch {
            if (expectedVersion < 0) {
                throw new IllegalArgumentException("Expected a nonnegative layout version");
            }
            Objects.requireNonNull(operations, "operations");
            if (operations.isEmpty() || operations.size() > MAX_OPERATIONS) {
                throw new IllegalArgumentException("Expected one to " + MAX_OPERATIONS + " operations");
            }
            operations = List.copyOf(operations);
        }
    }
}
