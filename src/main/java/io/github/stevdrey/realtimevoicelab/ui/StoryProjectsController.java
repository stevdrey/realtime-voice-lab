package io.github.stevdrey.realtimevoicelab.ui;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

import io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession;
import io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.StoryboardView;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard;
import io.github.stevdrey.realtimevoicelab.story.ComicPdfExporter;
import io.github.stevdrey.realtimevoicelab.story.StoryProjectStore;
import javafx.concurrent.Task;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;

public final class StoryProjectsController {
    private enum Operation { READ, WRITE }
    private static final Duration WRITE_SHUTDOWN_WAIT = Duration.ofSeconds(10);

    private final ExecutorService reads =
            Executors.newSingleThreadExecutor(Thread.ofVirtual().name("rvl-story-project-read").factory());
    private final ComicPdfExporter exporter = new ComicPdfExporter();
    private StoryProjectStore store;
    private RealtimeSession session;
    private Function<Window, Path> pdfDestination;
    private Runnable onOpened;
    private Button opener;
    private VBox workspace;
    private StoryboardView view;
    private Operation pending;
    private Runnable confirmedAction;
    private Runnable closeAfterWrite;
    private Thread writer;
    private boolean forceClose;
    private boolean disposed;

    @FXML private StackPane overlay;
    @FXML private VBox fields;
    @FXML private ComboBox<String> projects;
    @FXML private TextField name;
    @FXML private Button openButton;
    @FXML private Button deleteButton;
    @FXML private Button saveButton;
    @FXML private Button exportButton;
    @FXML private Button closeButton;
    @FXML private HBox confirmation;
    @FXML private Button confirmButton;
    @FXML private Button cancelButton;
    @FXML private Label feedback;

    void attach(Button opener, VBox workspace, StoryProjectStore store, RealtimeSession session,
                Function<Window, Path> pdfDestination, Runnable onOpened) {
        this.opener = opener;
        this.workspace = workspace;
        this.store = store;
        this.session = session;
        this.pdfDestination = pdfDestination;
        this.onOpened = onOpened;
        opener.managedProperty().bind(opener.visibleProperty());
        overlay.managedProperty().bind(overlay.visibleProperty());
        confirmation.managedProperty().bind(confirmation.visibleProperty());
        projects.valueProperty().addListener((observable, before, after) -> {
            if (after != null) {
                name.setText(after);
            }
            updateActions();
        });
        name.textProperty().addListener((observable, before, after) -> updateActions());
        opener.setOnAction(event -> show());
        overlay.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                if (confirmedAction != null) {
                    cancelConfirmation();
                } else if (!projects.isShowing()) {
                    close();
                } else {
                    projects.hide();
                }
                event.consume();
            }
        });
    }

    void render(boolean available, StoryboardView view) {
        boolean storyEnded = this.view != null && view == null;
        this.view = view;
        opener.setVisible(available);
        opener.setDisable(view != null && view.reviewing());
        if (storyEnded && confirmedAction != null) {
            cancelConfirmation();
            feedback.setText("The story session ended.");
        }
        updateActions();
    }

    private void updateActions() {
        boolean busy = pending != null;
        boolean reviewing = view != null && view.reviewing();
        boolean hasItems = view != null && !view.state().items().isEmpty();
        boolean hasScene = hasItems && view.state().items().stream().anyMatch(Storyboard.Scene.class::isInstance);
        boolean chosen = projects.getValue() != null;
        fields.setDisable(busy || confirmedAction != null);
        projects.setDisable(projects.getItems().isEmpty());
        openButton.setDisable(!chosen || reviewing);
        deleteButton.setDisable(!chosen);
        saveButton.setDisable(!hasItems || reviewing || name.getText().isBlank());
        exportButton.setDisable(!hasScene || reviewing);
        closeButton.setDisable(busy);
    }

    private void show() {
        if (overlay.isVisible()) {
            return;
        }
        overlay.setVisible(true);
        workspace.setDisable(true);
        runIo(Operation.READ, store::names, names -> {
            projects.getItems().setAll(names);
            feedback.setText(names.isEmpty() ? "No saved projects." : "");
        }, "Saved projects could not be listed.");
    }

    @FXML
    private void close() {
        if (pending != null) {
            return;
        }
        clearDialog();
        workspace.setDisable(false);
        opener.requestFocus();
    }

    private void clearDialog() {
        clearConfirmation();
        name.clear();
        projects.setValue(null);
        projects.getItems().clear();
        overlay.setVisible(false);
    }

    @FXML
    private void save() {
        final String target;
        try {
            // Validate the full edit after Unicode normalization. Truncation can change the file it targets.
            target = StoryProjectStore.normalizeName(name.getText());
        } catch (IllegalArgumentException invalid) {
            feedback.setText(invalid.getMessage());
            return;
        }
        var expected = view.state();
        boolean replace = projects.getItems().contains(target);
        Runnable save = () -> {
            if (!current(expected)) {
                feedback.setText("The storyboard changed. Review it before saving.");
                return;
            }
            var project = new Storyboard.Project(expected.items());
            runIo(Operation.WRITE, () -> {
                store.save(target, project, replace);
                return target;
            }, saved -> {
                if (!replace) {
                    projects.getItems().add(saved);
                    projects.getItems().sort(String::compareTo);
                }
                projects.getSelectionModel().select(saved);
                feedback.setText("Project saved.");
            }, "Project could not be saved. Reopen Projects to refresh the list.");
        };
        if (replace) {
            ask("Replace", "Replace the saved project “" + target + "” with this storyboard?", save);
        } else {
            save.run();
        }
    }

    @FXML
    private void open() {
        var selected = projects.getValue();
        var expected = view == null ? null : view.state();
        Runnable open = () -> runIo(Operation.READ, () -> store.load(selected), project -> {
            switch (session.openStoryProject(expected, project)) {
                case OPENED -> {
                    onOpened.run();
                    close();
                }
                case WITHHELD -> feedback.setText("This project has details that can't be shown. Edit the saved file or start a new story.");
                case FAILED -> feedback.setText("Comic Creator could not start. Check the session status, then try again.");
                case STALE -> feedback.setText("The story session changed. Review the workspace before opening a project.");
            }
        }, "Project could not be opened. The saved file may be missing or invalid.");
        if (expected == null) {
            open.run();
        } else {
            ask("Open project", "Replace the current workspace story? Save any edits you want to keep first.", open);
        }
    }

    @FXML
    private void delete() {
        var selected = projects.getValue();
        ask("Delete project", "Delete the saved project “" + selected + "” from this computer?", () -> runIo(Operation.WRITE, () -> {
            store.delete(selected);
            return selected;
        }, removed -> {
            projects.getItems().remove(removed);
            projects.setValue(null);
            feedback.setText("Project deleted.");
        }, "Project could not be deleted. Reopen Projects to refresh the list."));
    }

    @FXML
    private void exportPdf() {
        var expected = view.state();
        var destination = pdfDestination.apply(overlay.getScene().getWindow());
        if (destination == null) {
            return;
        }
        if (!destination.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            feedback.setText("Choose a filename ending in .pdf.");
            return;
        }
        if (!current(expected)) {
            feedback.setText("The storyboard changed. Review it before exporting.");
            return;
        }
        var project = new Storyboard.Project(expected.items());
        runIo(Operation.WRITE, () -> {
            exporter.export(project, destination);
            return destination;
        }, saved -> feedback.setText("PDF exported."), "The comic PDF could not be exported.");
    }

    private boolean current(Storyboard.State expected) {
        return view != null && !view.reviewing() && view.state() == expected;
    }

    private void ask(String action, String message, Runnable onConfirm) {
        confirmedAction = onConfirm;
        feedback.setText(message);
        confirmButton.setText(action);
        confirmation.setVisible(true);
        updateActions();
        cancelButton.requestFocus();
    }

    @FXML
    private void confirm() {
        var action = confirmedAction;
        clearConfirmation();
        action.run();
    }

    @FXML
    private void cancelConfirmation() {
        clearConfirmation();
        closeButton.requestFocus();
    }

    private void clearConfirmation() {
        confirmedAction = null;
        confirmation.setVisible(false);
        feedback.setText("");
        updateActions();
    }

    private <T> void runIo(Operation operation, Callable<T> work, Consumer<T> onSuccess, String failure) {
        var task = new Task<T>() {
            @Override
            protected T call() throws Exception {
                return work.call();
            }
        };
        pending = operation;
        feedback.setText("Working…");
        updateActions();
        task.setOnSucceeded(event -> {
            if (!disposed) {
                pending = null;
                var deferredClose = closeAfterWrite;
                closeAfterWrite = null;
                onSuccess.accept(task.getValue());
                updateActions();
                if (deferredClose != null) {
                    deferredClose.run();
                } else if (overlay.isVisible()) {
                    closeButton.requestFocus();
                }
            }
        });
        task.setOnFailed(event -> {
            if (!disposed) {
                pending = null;
                closeAfterWrite = null;
                feedback.setText(switch (task.getException()) {
                    case StoryProjectStore.ProjectPrivacyException withheld -> view != null && !view.finished()
                            ? withheld.getMessage() + " Close Projects and finish the guided outline before editing the storyboard."
                            : withheld.getMessage();
                    case StoryProjectStore.ProjectPublicationException unavailable -> unavailable.getMessage();
                    case ComicPdfExporter.PdfExportException exportFailed -> exportFailed.getMessage();
                    default -> failure;
                });
                updateActions();
                closeButton.requestFocus();
            }
        });
        if (operation == Operation.WRITE) {
            writer = Thread.ofPlatform().daemon(true).name("rvl-story-project-write").start(task);
        } else {
            reads.execute(task);
        }
    }

    boolean deferCloseWhileWriting(Runnable closeWindow) {
        if (pending != Operation.WRITE) {
            return false;
        }
        if (closeAfterWrite != null) {
            forceClose = true;
            return false;
        }
        closeAfterWrite = closeWindow;
        feedback.setText("Finishing the file operation before closing… Close again to quit and risk an incomplete write.");
        return true;
    }

    void dispose() {
        disposed = true;
        pending = null;
        closeAfterWrite = null;
        view = null;
        clearDialog();
        reads.shutdownNow();
        var write = writer;
        writer = null;
        if (!forceClose && write != null && write.isAlive()) {
            keepProcessAliveForWrite(write, WRITE_SHUTDOWN_WAIT);
        }
    }

    static Thread keepProcessAliveForWrite(Thread write, Duration wait) {
        // Keep the process alive briefly on direct shutdown without blocking the FX thread.
        return Thread.ofPlatform().daemon(false).name("rvl-story-write-shutdown").start(() -> {
            try {
                write.join(wait);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    static Path choosePdfDestination(Window owner) {
        var chooser = new FileChooser();
        chooser.setTitle("Export comic as PDF");
        chooser.setInitialFileName("comic.pdf");
        chooser.getExtensionFilters().setAll(new FileChooser.ExtensionFilter("PDF files", "*.pdf"));
        var file = chooser.showSaveDialog(owner);
        return file == null ? null : file.toPath();
    }
}
