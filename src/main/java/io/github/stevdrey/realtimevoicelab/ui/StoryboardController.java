package io.github.stevdrey.realtimevoicelab.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

import io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.StoryboardView;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Direction;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Edit;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Item;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Kind;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.State;
import javafx.beans.binding.Bindings;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

public final class StoryboardController {
    @FXML private VBox root;
    @FXML private FlowPane actions;
    @FXML private ListView<Row> items;
    @FXML private MenuButton itemActions;
    @FXML private MenuItem addPanel;
    @FXML private MenuItem addDialogue;
    @FXML private MenuItem moveEarlier;
    @FXML private MenuItem moveLater;
    @FXML private Button undo;
    @FXML private VBox editor;
    @FXML private Label editorLabel;
    @FXML private TextField detail;
    @FXML private ComboBox<Item> speaker;
    @FXML private Button save;
    @FXML private Label feedback;

    private static final String STALE = "The story changed. Review it and try again.";

    private BiPredicate<State, Edit> revise;
    private State rendered;
    // Feedback belongs to the operator's latest submission, not to earlier outcomes.
    private boolean awaiting;
    private String message = "";
    private Kind editorKind;
    private Item editorTarget;

    @FXML
    private void initialize() {
        for (var node : List.of(root, actions, items, editor, speaker, feedback)) {
            node.managedProperty().bind(node.visibleProperty());
        }
        items.visibleProperty().bind(editor.visibleProperty().not());
        items.setCellFactory(list -> new StoryCell());
        items.getSelectionModel().selectedItemProperty().addListener((observable, previous, next) -> updateActions());
        var blankDetail = Bindings.createBooleanBinding(() -> detail.getText().isBlank(), detail.textProperty());
        save.disableProperty().bind(blankDetail.or(speaker.visibleProperty().and(speaker.valueProperty().isNull())));
        speaker.setConverter(new StringConverter<>() {
            @Override
            public String toString(Item item) {
                return item == null ? "" : item.text();
            }

            @Override
            public Item fromString(String text) {
                return null;
            }
        });
    }

    void attach(BiPredicate<State, Edit> revise) {
        this.revise = revise;
    }

    void render(StoryboardView view) {
        root.setVisible(view != null);
        var next = view == null ? null : view.state();
        if (rendered != next) {
            var previous = selectedItem();
            closeEditor();
            rendered = next;
            items.getSelectionModel().clearSelection();
            if (next == null) {
                items.getItems().clear();
            } else {
                var rows = rows(next);
                items.getItems().setAll(rows);
                if (previous != null) {
                    rows.stream().filter(row -> row.item().id() == previous.id()).findFirst()
                            .ifPresent(items.getSelectionModel()::select);
                }
            }
        }
        actions.setVisible(view != null && view.finished() && !editor.isVisible());
        boolean reviewing = view != null && view.reviewing();
        actions.setDisable(reviewing);
        editor.setDisable(reviewing);
        if (view == null) {
            awaiting = false;
            message = "";
        } else if (awaiting && !reviewing) {
            awaiting = false;
            message = view.outcome().feedback();
        }
        showFeedback(awaiting && reviewing ? "Checking story detail…" : message);
        updateActions();
    }

    private void showFeedback(String text) {
        feedback.setText(text);
        feedback.setVisible(!text.isEmpty());
    }

    private void submit(Edit edit) {
        awaiting = true;
        if (!revise.test(rendered, edit)) {
            awaiting = false;
            message = STALE;
            showFeedback(message);
        }
    }

    private List<Row> rows(State state) {
        var rows = new ArrayList<Row>();
        var characters = state.siblings(Kind.CHARACTER, 0);
        characters.forEach(item -> rows.add(new Row(item, "Character")));
        int sceneNumber = 0;
        for (var scene : state.siblings(Kind.SCENE, 0)) {
            rows.add(new Row(scene, "Scene " + ++sceneNumber));
            int panelNumber = 0;
            for (var panel : state.siblings(Kind.PANEL, scene.id())) {
                rows.add(new Row(panel, "Panel " + ++panelNumber));
                for (var line : state.siblings(Kind.DIALOGUE, panel.id())) {
                    var name = characters.stream().filter(character -> character.id() == line.speakerId())
                            .findFirst().orElseThrow().text();
                    rows.add(new Row(line, name));
                }
            }
        }
        return rows;
    }

    private Item selectedItem() {
        var selection = items.getSelectionModel().getSelectedItem();
        return selection == null ? null : selection.item();
    }

    private void updateActions() {
        var item = selectedItem();
        addPanel.setDisable(item == null || item.kind() != Kind.SCENE);
        addDialogue.setDisable(item == null || item.kind() != Kind.PANEL);
        itemActions.setDisable(item == null);
        undo.setDisable(rendered == null || !rendered.canUndo());
        var siblings = item == null || rendered == null ? List.<Item>of()
                : rendered.siblings(item.kind(), item.parentId());
        int index = item == null ? -1 : siblings.indexOf(item);
        moveEarlier.setDisable(index < 1);
        moveLater.setDisable(index < 0 || index == siblings.size() - 1);
    }

    @FXML private void addCharacter() { openEditor(Kind.CHARACTER, null); }
    @FXML private void addScene() { openEditor(Kind.SCENE, null); }
    @FXML private void addPanel() { openEditor(Kind.PANEL, null); }
    @FXML private void addDialogue() { openEditor(Kind.DIALOGUE, null); }

    @FXML
    private void reviseItem() {
        var item = selectedItem();
        if (item != null) {
            openEditor(item.kind(), item);
        }
    }

    private void openEditor(Kind kind, Item target) {
        editorKind = kind;
        editorTarget = target;
        var field = switch (kind) {
            case CHARACTER -> "Character description";
            case SCENE -> "Scene setting";
            case PANEL -> "Panel description";
            case DIALOGUE -> "Dialogue";
        };
        editorLabel.setText(field);
        var baseline = target == null ? "" : target.text();
        var limit = baseline.length() > Storyboard.MAX_TEXT_CHARS
                ? Storyboard.MAX_STORED_CHARS : Storyboard.MAX_TEXT_CHARS;
        detail.setTextFormatter(TextInputLimit.formatter(limit));
        detail.setText(baseline);
        speaker.setVisible(kind == Kind.DIALOGUE);
        if (kind == Kind.DIALOGUE) {
            speaker.getItems().setAll(rendered.siblings(Kind.CHARACTER, 0));
            if (target != null) {
                speaker.getItems().stream().filter(item -> item.id() == target.speakerId()).findFirst()
                        .ifPresent(speaker::setValue);
            }
        }
        message = "";
        showFeedback(message);
        actions.setVisible(false);
        editor.setVisible(true);
        detail.requestFocus();
    }

    @FXML
    private void save() {
        if (!editor.isVisible() || save.isDisabled()) {
            return;
        }
        long speakerId = speaker.getValue() == null ? 0 : speaker.getValue().id();
        var parent = selectedItem();
        Edit edit = editorTarget == null
                ? new Storyboard.Add(editorKind, editorKind == Kind.CHARACTER || editorKind == Kind.SCENE || parent == null
                        ? 0 : parent.id(), speakerId, detail.getText())
                : new Storyboard.Revise(editorTarget.id(), speakerId, detail.getText());
        // An applied edit changes the state and closes the editor; a rejected one keeps the draft.
        submit(edit);
    }

    @FXML
    private void cancel() {
        closeEditor();
        actions.setVisible(true);
        message = "";
        showFeedback(message);
        items.requestFocus();
    }

    private void closeEditor() {
        editor.setVisible(false);
        editorKind = null;
        editorTarget = null;
        detail.clear();
        speaker.setValue(null);
        speaker.getItems().clear();
    }

    @FXML private void moveEarlier() { move(Direction.EARLIER); }
    @FXML private void moveLater() { move(Direction.LATER); }

    private void move(Direction direction) {
        var item = selectedItem();
        if (item != null) {
            submit(new Storyboard.Move(item.id(), direction));
        }
    }

    @FXML
    private void removeItem() {
        var item = selectedItem();
        if (item != null) {
            submit(new Storyboard.Remove(item.id()));
        }
    }

    @FXML
    private void undo() {
        submit(new Storyboard.Undo());
    }

    private record Row(Item item, String heading) {}

    private static final class StoryCell extends ListCell<Row> {
        private final Label heading = new Label();
        private final Label text = new Label();
        private final VBox card = new VBox(2, heading, text);

        StoryCell() {
            heading.setWrapText(true);
            heading.getStyleClass().add("storyboard-item-heading");
            text.setWrapText(true);
            card.setMinWidth(0);
            // Match the cell width so long descriptions wrap within the viewport.
            card.prefWidthProperty().bind(Bindings.createDoubleBinding(
                    () -> Math.max(0, getWidth() - snappedLeftInset() - snappedRightInset()),
                    widthProperty(), insetsProperty()));
        }

        @Override
        protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            if (empty || row == null) {
                heading.setText("");
                text.setText("");
                setAccessibleText(null);
                setGraphic(null);
                return;
            }
            var kindClass = switch (row.item().kind()) {
                case CHARACTER, SCENE -> "storyboard-root-item";
                case PANEL -> "storyboard-panel-item";
                case DIALOGUE -> "storyboard-dialogue-item";
            };
            card.getStyleClass().setAll(kindClass);
            heading.setText(row.heading());
            text.setText(row.item().text());
            setAccessibleText(row.heading() + " " + row.item().text());
            setGraphic(card);
        }
    }
}
