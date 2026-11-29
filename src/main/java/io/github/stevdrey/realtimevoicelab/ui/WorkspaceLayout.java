package io.github.stevdrey.realtimevoicelab.ui;

import java.util.Map;

import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.ControlSize;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.PanelVisibility;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.TranscriptPosition;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutation.Widget;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationState;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.NodeOrientation;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.Region;

/** Renders allowlisted layout preferences using fixed workspace nodes. */
final class WorkspaceLayout {
    private static final PseudoClass LARGE = PseudoClass.getPseudoClass("large");

    private final SplitPane panels;
    private final TextField composer;
    private final Region toyPanel;
    private final Map<Widget, Region> widgets;
    private boolean toyAvailable;

    WorkspaceLayout(SplitPane panels, TextField composer, Region toyPanel, Map<Widget, Region> widgets, Region widgetStrip) {
        this.panels = panels;
        this.composer = composer;
        this.toyPanel = toyPanel;
        this.widgets = Map.copyOf(widgets);

        // Mirror the split pane's slots without detaching either subtree or mirroring its content.
        // The workspace is left-to-right only; an RTL scene would need a base orientation here.
        panels.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT);
        panels.getItems().forEach(panel -> panel.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT));
        toyPanel.managedProperty().bind(toyPanel.visibleProperty());
        widgetStrip.managedProperty().bind(widgetStrip.visibleProperty());
        widgetStrip.visibleProperty().bind(widgets.get(Widget.TURN_COUNT).visibleProperty()
                .or(widgets.get(Widget.INPUT_TRANSCRIPTION).visibleProperty()));
        widgets.values().forEach(widget -> widget.managedProperty().bind(widget.visibleProperty()));
    }

    void setToyAvailable(UiMutationState state, boolean available) {
        renderToyVisibility(state, available);
        toyAvailable = available;
    }

    void render(UiMutationState next) {
        if (!Platform.isFxApplicationThread()) {
            throw new IllegalStateException("Layout changes require the FX Application Thread");
        }
        var orientation = next.transcriptPosition() == TranscriptPosition.LEFT
                ? NodeOrientation.LEFT_TO_RIGHT : NodeOrientation.RIGHT_TO_LEFT;
        if (panels.getNodeOrientation() != orientation) {
            panels.setNodeOrientation(orientation);
        }
        composer.pseudoClassStateChanged(LARGE, next.messageInputSize() == ControlSize.LARGE);
        renderToyVisibility(next, toyAvailable);
        widgets.forEach((id, node) -> {
            boolean visible = next.widgets().contains(id);
            if (node.isVisible() != visible) {
                node.setVisible(visible);
            }
        });
    }

    private void renderToyVisibility(UiMutationState next, boolean available) {
        boolean visible = available && next.toyPanelVisibility() == PanelVisibility.WHEN_AVAILABLE;
        if (toyPanel.isVisible() != visible) {
            toyPanel.setVisible(visible);
        }
    }
}
