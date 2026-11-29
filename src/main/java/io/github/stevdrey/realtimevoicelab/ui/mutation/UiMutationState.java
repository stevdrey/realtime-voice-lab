package io.github.stevdrey.realtimevoicelab.ui.mutation;

import java.util.Objects;
import java.util.Set;

import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.ControlSize;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.PanelVisibility;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.TranscriptPosition;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Widget;

/** Immutable workspace layout preferences at one revision. */
public record UiMutationState(long version, TranscriptPosition transcriptPosition, ControlSize messageInputSize,
                              PanelVisibility toyPanelVisibility, Set<Widget> widgets) {
    public static final UiMutationState INITIAL = new UiMutationState(0, TranscriptPosition.LEFT, ControlSize.STANDARD,
            PanelVisibility.WHEN_AVAILABLE);

    public UiMutationState(long version, TranscriptPosition transcriptPosition, ControlSize messageInputSize,
                           PanelVisibility toyPanelVisibility) {
        this(version, transcriptPosition, messageInputSize, toyPanelVisibility, Set.of());
    }

    public UiMutationState {
        if (version < 0) {
            throw new IllegalArgumentException("Expected a nonnegative layout version");
        }
        Objects.requireNonNull(transcriptPosition, "transcriptPosition");
        Objects.requireNonNull(messageInputSize, "messageInputSize");
        Objects.requireNonNull(toyPanelVisibility, "toyPanelVisibility");
        widgets = Set.copyOf(widgets);
    }

    UiMutationState atVersion(long nextVersion) {
        return new UiMutationState(nextVersion, transcriptPosition, messageInputSize, toyPanelVisibility, widgets);
    }
}
