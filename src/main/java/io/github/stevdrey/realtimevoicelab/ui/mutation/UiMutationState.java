package io.github.stevdrey.realtimevoicelab.ui.mutation;

import java.util.Objects;

import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.ControlSize;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.PanelVisibility;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.TranscriptPosition;

/** Immutable workspace layout preferences at one revision. */
public record UiMutationState(long version, TranscriptPosition transcriptPosition, ControlSize messageInputSize,
                              PanelVisibility toyPanelVisibility) {
    public static final UiMutationState INITIAL = new UiMutationState(0, TranscriptPosition.LEFT, ControlSize.STANDARD,
            PanelVisibility.WHEN_AVAILABLE);

    public UiMutationState {
        if (version < 0) {
            throw new IllegalArgumentException("Expected a nonnegative layout version");
        }
        Objects.requireNonNull(transcriptPosition, "transcriptPosition");
        Objects.requireNonNull(messageInputSize, "messageInputSize");
        Objects.requireNonNull(toyPanelVisibility, "toyPanelVisibility");
    }
}
