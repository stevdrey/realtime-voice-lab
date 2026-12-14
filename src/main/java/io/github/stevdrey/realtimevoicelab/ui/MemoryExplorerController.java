package io.github.stevdrey.realtimevoicelab.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

import io.github.stevdrey.realtimevoicelab.memory.MemoryExplorer;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Episode;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Kind;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Profile;
import io.github.stevdrey.realtimevoicelab.memory.MemoryRecord.Semantic;
import io.github.stevdrey.realtimevoicelab.memory.MemoryScope;
import io.github.stevdrey.realtimevoicelab.memory.MemoryScope.Audience;
import io.github.stevdrey.realtimevoicelab.memory.MemoryStore.Consent;
import io.github.stevdrey.realtimevoicelab.realtime.RoleDefinition;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard;
import javafx.concurrent.Task;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** One disconnected, modal visit. Only explicit operator actions can reach local storage. */
final class MemoryExplorerController {
    private static final int PAGE = 25;
    private record Row(MemoryRecord record, String score) {}
    private final Path directory;
    private final RoleDefinition role;
    private final boolean child;
    private final Runnable onClose;
    private MemoryExplorer explorer;
    private int offset;
    private Runnable confirmationAction;
    private Task<?> pending;
    private boolean disposed;

    @FXML private VBox dialog;
    @FXML private VBox fields;
    @FXML private VBox notes;
    @FXML private Label roleLabel;
    @FXML private ComboBox<String> profile;
    @FXML private ComboBox<String> project;
    @FXML private ComboBox<Kind> kind;
    @FXML private ComboBox<String> profileKey;
    @FXML private TextField query;
    @FXML private TextArea editor;
    @FXML private ListView<Row> results;
    @FXML private Label source;
    @FXML private Label searchHelp;
    @FXML private Label feedback;
    @FXML private HBox confirmation;
    @FXML private Button confirmButton;
    @FXML private Button cancelButton;
    @FXML private Button openButton;
    @FXML private Button closeButton;
    @FXML private Button consentButton;
    @FXML private Button saveButton;
    @FXML private Button deleteButton;
    @FXML private Button previous;
    @FXML private Button next;

    MemoryExplorerController(Path directory, RoleDefinition role, Runnable onClose) {
        this.directory = directory;
        this.role = role;
        child = role == RoleDefinition.COMIC_CREATOR_COACH;
        this.onClose = onClose;
    }

    @FXML
    private void initialize() {
        roleLabel.setText(role + (child ? " · Child" : " · Adult"));
        openButton.setText(child ? "Parent access…" : "Open");
        profile.getItems().setAll("Profile 1", "Profile 2", "Profile 3");
        project.getItems().setAll("No project", "Project 1", "Project 2", "Project 3");
        kind.getItems().setAll(Kind.SEMANTIC, Kind.EPISODIC, Kind.PROFILE);
        profileKey.getItems().setAll(MemoryExplorer.PROFILE_KEYS);
        for (var box : List.of(profile, project, kind, profileKey)) {
            box.getSelectionModel().selectFirst();
        }
        for (var node : List.of(notes, consentButton, confirmation, profileKey)) {
            node.managedProperty().bind(node.visibleProperty());
        }
        confirmation.setVisible(false);
        var limits = MemoryExplorer.SEARCH;
        searchHelp.setText(String.format(Locale.ROOT,
                "Untrusted text · Local word search · Top %d · Cosine ≥ %.2f · %,d UTF-8 bytes",
                limits.topK(), limits.minimumCosine(), limits.textBytes()));
        profile.setOnAction(event -> resetScope());
        project.setOnAction(event -> resetScope());
        kind.setOnAction(event -> browse());
        query.setTextFormatter(TextInputLimit.formatter(4096));
        editor.setTextFormatter(TextInputLimit.formatter(child ? Storyboard.MAX_TEXT_CHARS : MemoryRecord.MAX_TEXT_LENGTH));
        editor.textProperty().addListener((observable, old, text) -> saveButton.setDisable(text.isBlank()));
        results.getSelectionModel().selectedItemProperty().addListener((observable, old, row) -> inspect(row));
        results.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Row row, boolean empty) {
                super.updateItem(row, empty);
                setText(empty ? null : row.score() + row.record().content().text().replaceAll("\\s+", " "));
            }
        });
        dialog.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                if (confirmationAction != null) {
                    cancel();
                } else {
                    close();
                }
                event.consume();
            }
        });
        resetScope();
    }

    void requestFocus() {
        // Install the ScrollPane skin before requesting focus inside its content.
        dialog.applyCss();
        profile.requestFocus();
    }

    private void resetScope() {
        explorer = null;
        notes.setVisible(false);
        dialog.setMaxHeight(Region.USE_PREF_SIZE);
        consentButton.setVisible(false);
        clearResults();
        feedback.setText(child ? "Only a parent or guardian may open child memory."
                : "Open a profile and project to check consent. Memory is off by default.");
    }

    private void clearResults() {
        results.getItems().clear();
        inspect(null);
        query.setText("");
        previous.setDisable(true);
        next.setDisable(true);
    }

    private UUID slot(String type, int index) {
        return UUID.nameUUIDFromBytes(("rvl:memory:" + type + ":" + index).getBytes(StandardCharsets.UTF_8));
    }

    @FXML
    private void open() {
        int projectIndex = project.getSelectionModel().getSelectedIndex();
        var scope = new MemoryScope(slot("profile", profile.getSelectionModel().getSelectedIndex()), role,
                projectIndex == 0 ? Optional.empty() : Optional.of(slot("project", projectIndex)),
                child ? Audience.CHILD : Audience.ADULT);
        Runnable load = () -> {
            resetScope();
            run(false, () -> new MemoryExplorer(directory, scope), opened -> {
                explorer = opened;
                refresh();
            });
        };
        if (child) {
            ask("Confirm you are the parent or guardian for this profile. Opening does not grant consent.",
                    "I am the parent or guardian", load);
        } else {
            load.run();
        }
    }

    private void refresh() {
        var current = explorer;
        run(false, current::enabled, enabled -> {
            consentButton.setText(enabled ? "Revoke…" : child ? "Parent opt-in…" : "Enable…");
            consentButton.setVisible(true);
            notes.setVisible(enabled);
            dialog.setMaxHeight(enabled ? 510 : Region.USE_PREF_SIZE);
            if (enabled) {
                browse();
            } else {
                clearResults();
                feedback.setText("Memory is off for this profile, role and project.");
            }
        });
    }

    @FXML
    private void consent() {
        var current = explorer;
        if (notes.isVisible()) {
            ask("Revoke consent and delete all notes for this role?",
                    "Revoke and delete", () -> write(() -> {
                        current.revoke();
                        return true;
                    }));
        } else {
            var grant = child ? Consent.PARENTAL_OPT_IN : Consent.ADULT_OPT_IN;
            ask("Allow local storage of reviewed notes for this role until revoked?",
                    child ? "Give parental consent" : "Enable memory", () -> write(() -> {
                        current.enable(grant);
                        return true;
                    }));
        }
    }

    @FXML private void browse() { page(0); }
    @FXML private void previousPage() { page(offset - PAGE); }
    @FXML private void nextPage() { page(offset + PAGE); }

    private void page(int start) {
        var current = explorer;
        var type = kind.getValue();
        clearResults();
        run(false, () -> current.browse(type, PAGE + 1, start), records -> {
            offset = start;
            previous.setDisable(start == 0);
            next.setDisable(records.size() <= PAGE);
            results.getItems().setAll(records.stream().limit(PAGE).map(record -> new Row(record, "")).toList());
            feedback.setText(records.isEmpty() ? "No notes here. Write a note and choose Add."
                    : "Select a note to inspect or edit it.");
        });
    }

    @FXML
    private void search() {
        var current = explorer;
        var type = kind.getValue();
        var text = query.getText();
        if (text.isBlank()) {
            browse();
            return;
        }
        run(false, () -> current.search(type, text), hits -> {
            clearResults();
            query.setText(text);
            results.getItems().setAll(hits.stream().map(hit ->
                    new Row(hit.record(), String.format(Locale.ROOT, "%.3f  ", hit.cosine()))).toList());
            feedback.setText(hits.isEmpty() ? "No matches within the search limits." : "Ranked by local word overlap.");
        });
    }

    private void inspect(Row row) {
        var record = row == null ? null : row.record();
        profileKey.setVisible(kind.getValue() == Kind.PROFILE);
        profileKey.setDisable(record != null);
        if (record != null && record.content() instanceof Profile preference) {
            profileKey.setValue(preference.key());
        } else {
            profileKey.getSelectionModel().selectFirst();
        }
        source.setText(record == null ? "New note · " + (child ? "240" : "4,096") + " characters maximum"
                : record.provenance().origin() + " · Source " + record.provenance().sourceId()
                + "\nCreated " + record.createdAt() + " · Expires " + record.expiresAt());
        editor.setText(record == null ? "" : record.content().text());
        saveButton.setText(record == null ? "Add…" : "Save edit…");
        saveButton.setDisable(editor.getText().isBlank());
        deleteButton.setDisable(record == null);
    }

    @FXML
    private void newNote() {
        results.getSelectionModel().clearSelection();
        inspect(null);
        editor.requestFocus();
    }

    @FXML
    private void save() {
        var current = explorer;
        var row = results.getSelectionModel().getSelectedItem();
        var text = editor.getText();
        var type = kind.getValue();
        var key = profileKey.getValue();
        ask("I reviewed this fictional note. It contains no personal details, secrets or transcripts.",
                child ? "Save as parent" : "Save note", () -> write(() -> {
                    if (row != null) {
                        return current.edit(type, row.record().id(), text);
                    }
                    current.add(switch (type) {
                        case SEMANTIC -> new Semantic(text);
                        case EPISODIC -> new Episode(text);
                        case PROFILE -> new Profile(key, text);
                    });
                    return true;
                }));
    }

    @FXML
    private void delete() {
        var current = explorer;
        var id = results.getSelectionModel().getSelectedItem().record().id();
        ask("Delete the selected note and its vector?", "Delete note", () -> write(() -> current.delete(id)));
    }

    private void ask(String message, String action, Runnable confirmed) {
        feedback.setText(profile.getValue() + " · " + project.getValue() + " — " + message);
        confirmButton.setText(action);
        confirmationAction = confirmed;
        fields.setDisable(true);
        confirmation.setVisible(true);
        cancelButton.requestFocus();
    }

    @FXML
    private void cancel() {
        confirmationAction = null;
        confirmation.setVisible(false);
        fields.setDisable(false);
        feedback.setText("");
        closeButton.requestFocus();
    }

    @FXML
    private void confirm() {
        var action = confirmationAction;
        cancel();
        action.run();
    }

    private void write(Callable<Boolean> operation) {
        run(true, operation, success -> {
            if (success) {
                clearResults();
                refresh();
            } else {
                resetScope();
                feedback.setText("This note has expired or changed. Reopen memory to refresh.");
            }
        });
    }

    private <T> void run(boolean writing, Callable<T> work, Consumer<T> success) {
        if (disposed || pending != null) {
            return;
        }
        var task = new Task<T>() {
            @Override protected T call() throws Exception {
                return work.call();
            }
        };
        pending = task;
        fields.setDisable(true);
        closeButton.setDisable(writing);
        feedback.setText("Working…");
        task.setOnSucceeded(event -> {
            if (finish(task)) {
                success.accept(task.getValue());
            }
        });
        task.setOnFailed(event -> {
            if (finish(task)) {
                if (task.getException() instanceof IllegalArgumentException) {
                    feedback.setText("Use fictional words without personal details. Search requires the local word index.");
                } else {
                    resetScope();
                    feedback.setText("Memory operation failed. Reopen to check consent, available keys and storage.");
                }
            }
        });
        // Only one operation can be submitted while the fields are disabled. Finish confirmed writes on exit.
        Thread.ofPlatform().daemon(!writing).name("rvl-memory-explorer").start(task);
    }

    private boolean finish(Task<?> task) {
        if (disposed || pending != task) {
            return false;
        }
        pending = null;
        fields.setDisable(false);
        closeButton.setDisable(false);
        return true;
    }

    @FXML
    private void close() {
        if (!closeButton.isDisabled()) {
            dispose();
            onClose.run();
        }
    }

    void dispose() {
        disposed = true;
        if (pending != null && !closeButton.isDisabled()) {
            pending.cancel(true);
        }
        confirmationAction = null;
        resetScope();
    }
}
