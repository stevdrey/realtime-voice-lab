package io.github.stevdrey.realtimevoicelab.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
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
import io.github.stevdrey.realtimevoicelab.memory.MemoryStore.DuplicateProfileKeyException;
import io.github.stevdrey.realtimevoicelab.realtime.RoleDefinition;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.concurrent.Task;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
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
    private UUID conflictingPreference;
    private int offset;
    private Runnable confirmationAction;
    private Runnable undoNavigation;
    private boolean restoringSelection;
    private Node returnFocus;
    private Kind shownKind;
    private final StringProperty loadedText = new SimpleStringProperty("");
    private Task<?> pending;
    private boolean writing;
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
    @FXML private Label lengthWarning;
    @FXML private Label filterWarning;
    @FXML private Button normalizeButton;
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
        for (var node : List.of(notes, consentButton, confirmation, profileKey, lengthWarning, filterWarning,
                normalizeButton)) {
            node.managedProperty().bind(node.visibleProperty());
        }
        confirmation.setVisible(false);
        var limits = MemoryExplorer.SEARCH;
        searchHelp.setText(String.format(Locale.ROOT,
                "Untrusted text · Search by hash overlap · Top %d · %,d UTF-8 bytes for text and keys"
                        + "\nBrowse all · %d notes per page, independent of the search budget",
                limits.topK(), limits.textBytes(), PAGE));
        for (var slot : List.of(profile, project)) {
            slot.valueProperty().addListener((observable, before, after) ->
                    discardDraft(this::resetScope, () -> slot.setValue(before)));
        }
        shownKind = kind.getValue();
        kind.setOnAction(event -> changeKind());
        profileKey.valueProperty().addListener((observable, old, key) -> clearConflict());
        query.setTextFormatter(TextInputLimit.formatter(4096));
        // The child review limit applies to writes. Existing notes can use the full storage limit.
        editor.setTextFormatter(TextInputLimit.formatter(MemoryRecord.MAX_TEXT_LENGTH));
        lengthWarning.setText("Shorten this note to " + Storyboard.MAX_TEXT_CHARS + " characters or fewer to save.");
        lengthWarning.visibleProperty().bind(editor.lengthProperty().greaterThan(
                child ? Storyboard.MAX_TEXT_CHARS : MemoryRecord.MAX_TEXT_LENGTH));
        var invalid = lengthWarning.visibleProperty().or(
                Bindings.createBooleanBinding(() -> editor.getText().isBlank(), editor.textProperty()));
        var unchanged = editor.textProperty().isEqualTo(loadedText);
        saveButton.disableProperty().bind(invalid.or(unchanged));
        normalizeButton.visibleProperty().bind(filterWarning.visibleProperty().and(unchanged));
        normalizeButton.disableProperty().bind(invalid);
        var selection = results.getSelectionModel();
        selection.selectedItemProperty().addListener((observable, old, row) ->
                discardDraft(() -> inspect(row), () -> {
                    if (old == null) {
                        selection.clearSelection();
                    } else {
                        selection.select(old);
                    }
                }));
        results.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Row row, boolean empty) {
                super.updateItem(row, empty);
                setText(empty ? null : row.score() + row.record().content().text().replaceAll("\\s+", " "));
            }
        });
        dialog.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                var open = List.of(profile, project, kind, profileKey).stream().filter(ComboBox::isShowing).findFirst();
                if (open.isPresent()) {
                    open.get().hide();
                } else if (confirmationAction != null) {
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
        restoreSelection(() -> results.getItems().clear());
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
        discardDraft(this::openScope);
    }

    private void openScope() {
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
                page(0);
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

    @FXML private void browse() { discardDraft(() -> page(0)); }
    @FXML private void previousPage() { discardDraft(() -> page(offset - PAGE)); }
    @FXML private void nextPage() { discardDraft(() -> page(offset + PAGE)); }

    private boolean hasDraft() {
        return !editor.getText().equals(loadedText.get());
    }

    private void discardDraft(Runnable action) {
        discardDraft(action, null);
    }

    private void discardDraft(Runnable action, Runnable onCancel) {
        if (restoringSelection) {
            return;
        }
        if (hasDraft()) {
            showConfirmation("Discard unsaved text?", "Discard text", action);
            undoNavigation = onCancel;
        } else {
            action.run();
        }
    }

    // Programmatic changes during rollback or reset must not start another discard dialog.
    private void restoreSelection(Runnable change) {
        restoringSelection = true;
        try {
            change.run();
        } finally {
            restoringSelection = false;
        }
    }

    private void changeKind() {
        if (kind.getValue() == shownKind) {
            return;
        }
        if (results.getSelectionModel().getSelectedItem() == null) {
            // Choosing the kind of a new note must not erase its text.
            var draft = editor.getText();
            page(0);
            editor.setText(draft);
        } else {
            discardDraft(() -> page(0));
        }
    }

    private void page(int start) {
        var current = explorer;
        var type = kind.getValue();
        shownKind = type;
        clearResults();
        run(false, () -> current.browse(type, PAGE + 1, start), records -> {
            offset = start;
            previous.setDisable(start == 0);
            next.setDisable(records.size() <= PAGE);
            results.getItems().setAll(records.stream().limit(PAGE).map(record -> new Row(record, "")).toList());
            suggestProfileKey();
            feedback.setText(records.isEmpty() ? "No notes here. Reopen to check consent."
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
        discardDraft(() -> run(false, () -> current.search(type, text), found -> {
            var hits = found.hits();
            clearResults();
            query.setText(text);
            results.getItems().setAll(hits.stream().map(hit ->
                    new Row(hit.record(), String.format(Locale.ROOT, "%.3f  ", hit.cosine()))).toList());
            suggestProfileKey();
            var status = !hits.isEmpty() ? "Ranked by hash overlap. Different words can match. "
                    : found.omitted() == 0 ? "No matches within the search limits." : "";
            if (found.omitted() > 0) {
                status += found.omitted() + (found.omitted() == 1 ? " match" : " matches")
                        + " left out by the size limit. Use Browse all.";
            }
            feedback.setText(status.strip());
        }));
    }

    private void suggestProfileKey() {
        // Results can be filtered or stale. The store checks uniqueness again under the write lock.
        var keys = MemoryExplorer.PROFILE_KEYS;
        profileKey.setValue(keys.stream().filter(key -> results.getItems().stream().noneMatch(row ->
                row.record().content() instanceof Profile saved && saved.key().equals(key)))
                .findFirst().orElse(keys.getFirst()));
    }

    private void inspect(Row row) {
        clearConflict();
        var record = row == null ? null : row.record();
        profileKey.setVisible(kind.getValue() == Kind.PROFILE);
        profileKey.setDisable(record != null);
        if (record != null && record.content() instanceof Profile preference) {
            profileKey.setValue(preference.key());
        } else {
            suggestProfileKey();
        }
        source.setText(record == null ? "New note · " + (child ? "240" : "4,096") + " characters maximum"
                : record.provenance().origin() + " · Source " + record.provenance().sourceId()
                + "\nCreated " + record.createdAt() + " · Expires " + record.expiresAt());
        var original = record == null ? "" : record.content().text();
        editor.setText(original);
        // JavaFX can remove control characters. Track user edits separately from that conversion.
        loadedText.set(editor.getText());
        filterWarning.setVisible(!original.equals(loadedText.get()));
        saveButton.setText(record == null ? "Add…" : "Save edit…");
        deleteButton.setDisable(record == null);
    }

    private void clearConflict() {
        if (conflictingPreference != null) {
            conflictingPreference = null;
            saveButton.setText("Add…");
            feedback.setText("");
        }
    }

    @FXML
    private void newNote() {
        discardDraft(() -> {
            restoreSelection(() -> results.getSelectionModel().clearSelection());
            inspect(null);
            returnFocus = null;
            editor.requestFocus();
        });
    }

    @FXML
    private void save() {
        var current = explorer;
        var row = results.getSelectionModel().getSelectedItem();
        var text = editor.getText();
        var type = kind.getValue();
        var key = profileKey.getValue();
        var target = row == null ? conflictingPreference : row.record().id();
        var review = "I reviewed this fictional note. It contains no personal details, secrets or transcripts.";
        var action = child ? "Save as parent" : "Save note";
        if (filterWarning.isVisible()) {
            review = "Replace the original with the displayed text? Hidden characters will be lost. " + review;
            action = "Replace original";
        } else if (conflictingPreference != null) {
            review = "Replace the saved value for " + key + "? " + review;
            action = "Replace preference";
        }
        ask(review, action, () -> write(() -> {
            if (target != null) {
                return current.edit(type, target, text);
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
        showConfirmation(profile.getValue() + " · " + project.getValue() + " — " + message, action, confirmed);
    }

    private void showConfirmation(String message, String action, Runnable confirmed) {
        feedback.setText(message);
        confirmButton.setText(action);
        confirmationAction = confirmed;
        rememberFocus();
        fields.setDisable(true);
        confirmation.setVisible(true);
        cancelButton.requestFocus();
    }

    @FXML
    private void cancel() {
        var undo = undoNavigation;
        dismiss();
        if (undo != null) {
            restoreSelection(undo);
        }
        kind.setValue(shownKind);
        restoreFocus();
    }

    private void dismiss() {
        confirmationAction = null;
        undoNavigation = null;
        confirmation.setVisible(false);
        fields.setDisable(false);
        feedback.setText("");
    }

    private void rememberFocus() {
        if (returnFocus == null) {
            returnFocus = dialog.getScene().getFocusOwner();
        }
    }

    /** Waits for chained operations, then skips controls that are now disabled or hidden. */
    private void restoreFocus() {
        if (pending != null) {
            return;
        }
        var previous = returnFocus;
        returnFocus = null;
        for (var target : Arrays.asList(previous, editor, openButton)) {
            if (target != null) {
                target.requestFocus();
                if (dialog.getScene().getFocusOwner() == target) {
                    return;
                }
            }
        }
    }

    @FXML
    private void confirm() {
        var action = confirmationAction;
        dismiss();
        action.run();
        if (!disposed && confirmationAction == null && returnFocus != null) {
            restoreFocus();
        }
    }

    private void write(Callable<Boolean> operation) {
        run(true, operation, success -> {
            if (success) {
                clearResults();
                refresh();
            } else if (hasDraft()) {
                keepDraftAsNew("This note has expired or changed. Your text is kept as a new note.");
            } else {
                resetScope();
                feedback.setText("This note has expired or changed. Reopen memory to refresh.");
            }
        });
    }

    private void keepDraftAsNew(String message) {
        var draft = editor.getText();
        var key = profileKey.getValue();
        clearResults();
        profileKey.setValue(key);
        editor.setText(draft);
        feedback.setText(message);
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
        this.writing = writing;
        rememberFocus();
        // Enter and Space do nothing here. Otherwise JavaFX would move focus to Close while the fields are disabled.
        dialog.requestFocus();
        fields.setDisable(true);
        closeButton.setDisable(writing || hasDraft());
        feedback.setText("Working…");
        task.setOnSucceeded(event -> {
            if (finish(task)) {
                success.accept(task.getValue());
                restoreFocus();
            }
        });
        task.setOnFailed(event -> {
            if (finish(task)) {
                if (task.getException() instanceof DuplicateProfileKeyException conflict) {
                    conflictingPreference = conflict.existingId();
                    saveButton.setText("Edit existing…");
                    feedback.setText("This preference key is in use. Choose another key or edit the existing preference.");
                    returnFocus = profileKey;
                } else if (task.getException() instanceof IllegalArgumentException) {
                    feedback.setText("Use fictional words without personal details. Search requires the local word index.");
                } else if (hasDraft() && task.getException() instanceof IllegalStateException) {
                    keepDraftAsNew("Memory is no longer enabled here. Copy your text, then reopen memory.");
                } else if (hasDraft()) {
                    feedback.setText("Memory operation failed. Your text is kept. Try again, or copy it before closing.");
                } else {
                    resetScope();
                    feedback.setText("Memory operation failed. Reopen to check consent, available keys and storage.");
                }
                restoreFocus();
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
        if (closeButton.isDisabled()) {
            return;
        }
        if (confirmationAction != null) {
            cancel();
            return;
        }
        discardDraft(() -> {
            dispose();
            onClose.run();
        });
    }

    void dispose() {
        disposed = true;
        if (pending != null && !writing) {
            pending.cancel(true);
        }
        confirmationAction = null;
        undoNavigation = null;
        resetScope();
    }
}
