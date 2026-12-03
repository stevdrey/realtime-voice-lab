package io.github.stevdrey.realtimevoicelab.ui;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Predicate;

import io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.SettingsView;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Mode;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Model;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Preset;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.ToolPreset;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.TurnDetection;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Voice;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

public final class SessionSettingsController {
    private final SettingsView settings;
    private final boolean connected;
    private final Predicate<SessionSettings> apply;
    private final Runnable close;
    private final Runnable stopListening;
    private final Runnable cancelTurn;
    private final EnumMap<Preset, String> drafts = new EnumMap<>(Preset.class);
    private final SimpleBooleanProperty canEdit = new SimpleBooleanProperty();
    private final SimpleBooleanProperty voiceLocked = new SimpleBooleanProperty();
    private Mode unrestrictedMode;
    private ToolPreset unrestrictedTools;

    @FXML private VBox dialog;
    @FXML private ComboBox<Model> model;
    @FXML private ComboBox<Voice> voice;
    @FXML private ComboBox<Mode> mode;
    @FXML private ComboBox<TurnDetection> turnDetection;
    @FXML private ComboBox<Preset> preset;
    @FXML private ComboBox<ToolPreset> toolPreset;
    @FXML private TextArea instructions;
    @FXML private Label reconnectHelp;
    @FXML private Label error;
    @FXML private Button applyButton;
    @FXML private Button cancelButton;
    @FXML private HBox listeningControls;
    @FXML private Region recordingRing;
    @FXML private Label listeningStatus;
    @FXML private Button stopListeningButton;
    @FXML private Button stopTurnButton;
    @FXML private Button resetInstructionsButton;

    SessionSettingsController(SettingsView settings, boolean connected, Predicate<SessionSettings> apply,
                              Runnable close, Runnable stopListening, Runnable cancelTurn) {
        this.settings = settings;
        this.connected = connected;
        this.apply = apply;
        this.close = close;
        this.stopListening = stopListening;
        this.cancelTurn = cancelTurn;
        refresh(settings);
    }

    boolean refresh(SettingsView current) {
        if (current.applying() || !settings.values().equals(current.values())) {
            return false;
        }
        canEdit.set(current.canEdit());
        voiceLocked.set(current.voiceLocked());
        return true;
    }

    void requestFocus() {
        preset.requestFocus();
    }

    void renderListening(boolean listening, boolean recording, String status) {
        if (!listening && stopListeningButton.isFocused()) {
            cancelButton.requestFocus();
        }
        listeningControls.setVisible(listening);
        recordingRing.setVisible(recording);
        listeningStatus.setText(listening ? status : "");
    }

    void renderTurn(boolean canCancel, boolean playing) {
        if (!canCancel && stopTurnButton.isFocused()) {
            cancelButton.requestFocus();
        }
        stopTurnButton.setVisible(canCancel);
        stopTurnButton.setText(playing ? "Stop" : "Cancel turn");
        stopTurnButton.setAccessibleText(playing ? "Stop playback" : "Cancel turn");
    }

    @FXML
    private void initialize() {
        var current = settings.values();
        model.getItems().setAll(Model.values());
        model.setValue(current.model());
        voice.getItems().setAll(Voice.values());
        voice.setValue(current.voice());
        mode.getItems().setAll(Mode.values());
        mode.setValue(current.mode());
        unrestrictedMode = current.role().fixedText() ? SessionSettings.DEFAULT.mode() : current.mode();
        unrestrictedTools = current.role().fixedText() ? SessionSettings.DEFAULT.toolPreset() : current.toolPreset();
        turnDetection.getItems().setAll(TurnDetection.values());
        turnDetection.setValue(current.turnDetection());
        turnDetection.disableProperty().bind(mode.valueProperty().isEqualTo(Mode.TEXT));
        preset.getItems().setAll(Preset.values());
        preset.setValue(preset.getItems().stream().filter(option -> option.role() == current.role()).findFirst()
                .orElseThrow());
        showToolPresets(preset.getValue(), current.toolPreset());
        instructions.setText(current.instructions());
        instructions.setTextFormatter(TextInputLimit.formatter(SessionSettings.MAX_INSTRUCTION_CHARS));
        var local = preset.valueProperty().isEqualTo(Preset.COMIC_CREATOR_COACH);
        var fixedText = Bindings.createBooleanBinding(() -> preset.getValue().role().fixedText(), preset.valueProperty());
        if (connected) {
            model.setDisable(true);
        } else {
            model.disableProperty().bind(local);
        }
        var changingRole = Bindings.createBooleanBinding(
                () -> preset.getValue().role() != current.role(), preset.valueProperty());
        voice.disableProperty().bind(local.or(voiceLocked.and(changingRole.not())));
        voiceLocked.addListener((observable, previous, locked) -> {
            if (locked && !changingRole.get()) {
                voice.setValue(current.voice());
            }
        });
        changingRole.addListener((observable, previous, changing) -> {
            // A locked voice can only change as part of a role switch.
            if (!changing && voiceLocked.get()) {
                voice.setValue(current.voice());
            }
        });
        mode.disableProperty().bind(fixedText);
        toolPreset.disableProperty().bind(connected ? fixedText.or(changingRole.not()) : fixedText);
        instructions.editableProperty().bind(fixedText.not());
        preset.valueProperty().addListener((observable, previous, selected) -> {
            if (selected.role().fixedText()) {
                if (!previous.role().fixedText()) {
                    unrestrictedMode = mode.getValue();
                    unrestrictedTools = toolPreset.getValue();
                }
                mode.setValue(Mode.TEXT);
            } else if (previous.role().fixedText()) {
                mode.setValue(unrestrictedMode);
            }
            var preferred = selected.role() == current.role() && connected ? current.toolPreset()
                    : previous.role().fixedText() ? unrestrictedTools : toolPreset.getValue();
            showToolPresets(selected, preferred);
            if (!previous.role().fixedText()) {
                drafts.put(previous, instructions.getText());
            }
            instructions.setText(drafts.getOrDefault(selected,
                    selected.role() == current.role() ? current.instructions() : selected.instructions()));
        });
        var defaultHelp = Bindings.when(voiceLocked)
                .then("Disconnect and reconnect to change the model, voice, or tool preset.")
                .otherwise(connected ? "Disconnect and reconnect to change the model or tool preset."
                        : "Saved settings apply when you connect.");
        var help = Bindings.when(local)
                .then("Comic Creator Coach runs locally. Ideas are cleared when you end the story session.")
                .otherwise(Bindings.when(fixedText)
                        .then("Restricted Interviewer uses text, fixed instructions, and no tools.")
                        .otherwise(defaultHelp));
        if (connected) {
            applyButton.textProperty().bind(Bindings.when(changingRole).then("Switch and disconnect").otherwise("Apply"));
            applyButton.disableProperty().bind(changingRole.not().and(canEdit.not()));
            reconnectHelp.textProperty().bind(Bindings.when(changingRole)
                    .then("Switching ends the current session and clears the conversation. Click Connect to start again.")
                    .otherwise(help));
        } else {
            applyButton.setText("Save");
            reconnectHelp.textProperty().bind(help);
        }
        dialog.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                List.of(model, voice, mode, turnDetection, preset, toolPreset).stream()
                        .filter(ComboBox::isShowing).findFirst()
                        .ifPresentOrElse(ComboBox::hide, this::cancel);
                event.consume();
            }
        });
        error.managedProperty().bind(error.visibleProperty());
        resetInstructionsButton.disableProperty().bind(fixedText.or(Bindings.createBooleanBinding(
                () -> preset.getValue().instructions().equals(instructions.getText()),
                instructions.textProperty(), preset.valueProperty())));
        stopTurnButton.managedProperty().bind(stopTurnButton.visibleProperty());
        stopTurnButton.setOnAction(event -> cancelTurn.run());
        listeningControls.managedProperty().bind(listeningControls.visibleProperty());
        recordingRing.managedProperty().bind(recordingRing.visibleProperty());
        stopListeningButton.setOnAction(event -> stopListening.run());
    }

    private void showToolPresets(Preset selected, ToolPreset preferred) {
        var allowed = selected.role().toolPresets();
        var options = Arrays.stream(ToolPreset.values()).filter(allowed::contains).toList();
        toolPreset.getItems().setAll(options);
        toolPreset.setValue(options.contains(preferred) ? preferred : options.getFirst());
    }

    @FXML
    private void apply() {
        var role = preset.getValue().role();
        var detection = role.fixedText() ? TurnDetection.MANUAL : turnDetection.getValue();
        var requested = new SessionSettings(model.getValue(), voice.getValue(), mode.getValue(),
                instructions.getText(), detection, toolPreset.getValue(), role);
        if (apply.test(requested)) {
            close.run();
        } else {
            error.setVisible(true);
        }
    }

    @FXML
    private void resetInstructions() {
        instructions.setText(preset.getValue().instructions());
    }

    @FXML
    private void cancel() {
        close.run();
    }
}
