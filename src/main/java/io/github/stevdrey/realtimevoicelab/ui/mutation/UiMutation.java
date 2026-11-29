package io.github.stevdrey.realtimevoicelab.ui.mutation;

import java.util.List;
import java.util.Objects;

/** Declarative layout intent with a stable component ID and a typed value. */
public sealed interface UiMutation permits UiMutation.MoveTranscript, UiMutation.ResizeControl,
        UiMutation.SetPanelVisibility, UiMutation.SetWidgetPresence {
    String componentId();

    Property property();

    enum Property {
        TRANSCRIPT_POSITION, CONTROL_SIZE, PANEL_VISIBILITY, WIDGET_PRESENCE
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

    enum Widget {
        TURN_COUNT("turn-count"), INPUT_TRANSCRIPTION("input-transcription");

        private final String id;

        Widget(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }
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

    record SetWidgetPresence(String componentId, boolean present) implements UiMutation {
        public SetWidgetPresence {
            Objects.requireNonNull(componentId, "componentId");
        }

        @Override
        public Property property() {
            return Property.WIDGET_PRESENCE;
        }
    }

    /**
     * A version-checked group of operations.
     *
     * <p>The constructor throws {@link IllegalArgumentException} for a negative version or for zero or more than
     * {@link #MAX_OPERATIONS} operations, and {@link NullPointerException} for a null list or element. Callers that
     * build a batch from untrusted tool arguments must catch these and report a fixed rejection without echoing input.
     */
    record Batch(long expectedVersion, List<UiMutation> operations) {
        public static final int MAX_OPERATIONS = 3;

        public Batch {
            if (expectedVersion < 0) {
                throw new IllegalArgumentException("Expected a nonnegative layout version");
            }
            Objects.requireNonNull(operations, "operations");
            operations = List.copyOf(operations);
            if (operations.isEmpty() || operations.size() > MAX_OPERATIONS) {
                throw new IllegalArgumentException("Expected one to " + MAX_OPERATIONS + " operations");
            }
        }
    }
}
