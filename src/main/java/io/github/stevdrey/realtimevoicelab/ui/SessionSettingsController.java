package io.github.stevdrey.realtimevoicelab.ui;

import java.util.Arrays;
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
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.stage.Stage;

public final class SessionSettingsController {
    private final Stage dialog;
    private final SettingsView settings;
    private final boolean connected;
    private final Predicate<SessionSettings> apply;
    private Mode unrestrictedMode;
    private ToolPreset unrestrictedTools;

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

    SessionSettingsController(Stage dialog, SettingsView settings, boolean connected, Predicate<SessionSettings> apply) {
        this.dialog = dialog;
        this.settings = settings;
        this.connected = connected;
        this.apply = apply;
    }

    @FXML
    private void initialize() {
        var current = settings.values();
        model.getItems().setAll(Model.values());
        model.setValue(current.model());
        model.setDisable(connected);
        voice.getItems().setAll(Voice.values());
        voice.setValue(current.voice());
        voice.setDisable(settings.voiceLocked());
        mode.getItems().setAll(Mode.values());
        mode.setValue(current.mode());
        unrestrictedMode = current.restrictedInterviewer() ? SessionSettings.DEFAULT.mode() : current.mode();
        unrestrictedTools = current.restrictedInterviewer() ? SessionSettings.DEFAULT.toolPreset() : current.toolPreset();
        turnDetection.getItems().setAll(TurnDetection.values());
        turnDetection.setValue(current.turnDetection());
        turnDetection.disableProperty().bind(mode.valueProperty().isEqualTo(Mode.TEXT));
        preset.getItems().setAll(Preset.values());
        preset.setValue(preset.getItems().stream().filter(option -> option.role() == current.role()).findFirst()
                .orElseThrow());
        showToolPresets(preset.getValue(), current.toolPreset());
        instructions.setText(current.instructions());
        instructions.setTextFormatter(TextInputLimit.formatter(SessionSettings.MAX_INSTRUCTION_CHARS));
        var restricted = preset.valueProperty().isEqualTo(Preset.RESTRICTED_INTERVIEWER);
        var changingRole = Bindings.createBooleanBinding(
                () -> preset.getValue().role() != current.role(), preset.valueProperty());
        mode.disableProperty().bind(restricted);
        toolPreset.disableProperty().bind(connected ? restricted.or(changingRole.not()) : restricted);
        instructions.editableProperty().bind(restricted.not());
        preset.valueProperty().addListener((observable, previous, selected) -> {
            if (selected == Preset.RESTRICTED_INTERVIEWER) {
                unrestrictedMode = mode.getValue();
                unrestrictedTools = toolPreset.getValue();
                mode.setValue(Mode.TEXT);
            } else if (previous == Preset.RESTRICTED_INTERVIEWER) {
                mode.setValue(unrestrictedMode);
            }
            var preferred = selected.role() == current.role() && connected ? current.toolPreset()
                    : previous == Preset.RESTRICTED_INTERVIEWER ? unrestrictedTools : toolPreset.getValue();
            showToolPresets(selected, preferred);
            instructions.setText(selected.role() == current.role() ? current.instructions() : selected.instructions());
        });
        var defaultHelp = connected
                ? settings.voiceLocked()
                    ? "Disconnect and reconnect to change the model, voice, or tool preset."
                    : "Disconnect and reconnect to change the model or tool preset."
                : "Saved settings apply when you connect.";
        var help = Bindings.when(restricted)
                .then("Restricted Interviewer uses text, fixed instructions, and no tools.")
                .otherwise(defaultHelp);
        if (connected) {
            applyButton.textProperty().bind(Bindings.when(changingRole).then("Switch and disconnect").otherwise("Apply"));
            if (!settings.canEdit()) {
                applyButton.disableProperty().bind(changingRole.not());
            }
            reconnectHelp.textProperty().bind(Bindings.when(changingRole)
                    .then("Switching ends the current session and clears the conversation. Click Connect to start again.")
                    .otherwise(help));
        } else {
            applyButton.setText("Save");
            reconnectHelp.textProperty().bind(help);
        }
        error.managedProperty().bind(error.visibleProperty());
    }

    private void showToolPresets(Preset selected, ToolPreset preferred) {
        var allowed = selected.role().toolPresets();
        var options = Arrays.stream(ToolPreset.values()).filter(allowed::contains).toList();
        toolPreset.getItems().setAll(options);
        toolPreset.setValue(options.contains(preferred) ? preferred : options.getFirst());
    }

    @FXML
    private void apply() {
        var requested = preset.getValue() == Preset.RESTRICTED_INTERVIEWER
                ? SessionSettings.restrictedInterviewer(model.getValue(), voice.getValue())
                : new SessionSettings(model.getValue(), voice.getValue(), mode.getValue(),
                        instructions.getText(), turnDetection.getValue(), toolPreset.getValue(), preset.getValue().role());
        if (apply.test(requested)) {
            dialog.close();
        } else {
            error.setVisible(true);
        }
    }

    @FXML
    private void cancel() {
        dialog.close();
    }
}
