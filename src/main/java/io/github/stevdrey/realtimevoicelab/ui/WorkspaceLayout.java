package io.github.stevdrey.realtimevoicelab.ui;

import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Batch;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.ControlSize;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.PanelVisibility;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.TranscriptPosition;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry.Result;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationRegistry.Status;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationState;
import javafx.css.PseudoClass;
import javafx.geometry.NodeOrientation;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.Region;

/** Owns the FX transaction for the allowlisted layout preferences. */
final class WorkspaceLayout {
    private static final PseudoClass LARGE = PseudoClass.getPseudoClass("large");

    private final UiMutationRegistry registry = new UiMutationRegistry();
    private final SplitPane panels;
    private final TextField composer;
    private final Region toyPanel;
    private UiMutationState state = UiMutationState.INITIAL;
    private boolean toyAvailable;

    WorkspaceLayout(SplitPane panels, TextField composer, Region toyPanel) {
        this.panels = panels;
        this.composer = composer;
        this.toyPanel = toyPanel;

        // Mirror the split pane's slots without detaching either subtree or mirroring its content.
        // The workspace is left-to-right only; an RTL scene would need a base orientation here.
        panels.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT);
        panels.getItems().forEach(panel -> panel.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT));
        toyPanel.managedProperty().bind(toyPanel.visibleProperty());
    }

    UiMutationState state() {
        return state;
    }

    Result apply(Batch batch) {
        var result = registry.evaluate(state, batch);
        if (result.status() == Status.APPLIED) {
            try {
                render(result.state());
            } catch (RuntimeException failure) {
                try {
                    render(state);
                } catch (RuntimeException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
            state = result.state();
        }
        return result;
    }

    void setToyAvailable(boolean available) {
        renderToyVisibility(state, available);
        toyAvailable = available;
    }

    private void render(UiMutationState next) {
        var orientation = next.transcriptPosition() == TranscriptPosition.LEFT
                ? NodeOrientation.LEFT_TO_RIGHT : NodeOrientation.RIGHT_TO_LEFT;
        if (panels.getNodeOrientation() != orientation) {
            panels.setNodeOrientation(orientation);
        }
        composer.pseudoClassStateChanged(LARGE, next.messageInputSize() == ControlSize.LARGE);
        renderToyVisibility(next, toyAvailable);
    }

    private void renderToyVisibility(UiMutationState next, boolean available) {
        boolean visible = available && next.toyPanelVisibility() == PanelVisibility.WHEN_AVAILABLE;
        if (toyPanel.isVisible() != visible) {
            toyPanel.setVisible(visible);
        }
    }
}
