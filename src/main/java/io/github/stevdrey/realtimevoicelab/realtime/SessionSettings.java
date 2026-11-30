package io.github.stevdrey.realtimevoicelab.realtime;

import java.util.Objects;

public record SessionSettings(Model model, Voice voice, Mode mode, String instructions, TurnDetection turnDetection,
                              ToolPreset toolPreset, RoleDefinition role) {
    public static final int MAX_INSTRUCTION_CHARS = 4_000;
    public static final SessionSettings DEFAULT = new SessionSettings(
            Model.MINI, Voice.MARIN, Mode.AUDIO, Preset.FREE_CONVERSATION.instructions());

    /** Creates Free Conversation settings. Use the canonical constructor to select another role. */
    public SessionSettings(Model model, Voice voice, Mode mode, String instructions) {
        this(model, voice, mode, instructions, TurnDetection.MANUAL);
    }

    /** Creates Free Conversation settings. Use the canonical constructor to select another role. */
    public SessionSettings(Model model, Voice voice, Mode mode, String instructions, TurnDetection turnDetection) {
        this(model, voice, mode, instructions, turnDetection, ToolPreset.DEMO_COUNTER);
    }

    /** Creates Free Conversation settings. Use the canonical constructor to select another role. */
    public SessionSettings(Model model, Voice voice, Mode mode, String instructions, TurnDetection turnDetection,
                           ToolPreset toolPreset) {
        this(model, voice, mode, instructions, turnDetection, toolPreset, RoleDefinition.FREE_CONVERSATION);
    }

    public SessionSettings {
        Objects.requireNonNull(model);
        Objects.requireNonNull(voice);
        Objects.requireNonNull(mode);
        Objects.requireNonNull(instructions);
        Objects.requireNonNull(turnDetection);
        Objects.requireNonNull(toolPreset);
        Objects.requireNonNull(role);
        if (instructions.length() > MAX_INSTRUCTION_CHARS) {
            throw new IllegalArgumentException("Instructions exceed the session limit");
        }
        if (!role.toolPresets().contains(toolPreset)) {
            throw new IllegalArgumentException("Tool preset is unavailable for the selected role");
        }
        if (role.fixedText() && (mode != Mode.TEXT || turnDetection != TurnDetection.MANUAL
                || !role.instructions().equals(instructions))) {
            throw new IllegalArgumentException(role + " requires its fixed instructions, text and no tools");
        }
    }

    public static SessionSettings restrictedInterviewer(Model model, Voice voice) {
        return new SessionSettings(model, voice, Mode.TEXT, Preset.RESTRICTED_INTERVIEWER.instructions(),
                TurnDetection.MANUAL, ToolPreset.NONE, RoleDefinition.RESTRICTED_INTERVIEWER);
    }

    public boolean restrictedInterviewer() {
        return role.restrictedInterviewer();
    }

    public RoleDefinition.WorkspaceCapability workspaceCapability() {
        return role.workspaceCapability(toolPreset);
    }

    /** Compares effective provider configuration, excluding local-only settings. */
    boolean sameProviderSettings(SessionSettings other) {
        return model == other.model && voice == other.voice && mode == other.mode
                && instructions.equals(other.instructions)
                && effectiveTurnDetection() == other.effectiveTurnDetection()
                && toolPreset == other.toolPreset;
    }

    public SessionSettings withModel(Model selected) {
        return new SessionSettings(selected, voice, mode, instructions, turnDetection, toolPreset, role);
    }

    public enum Model {
        MINI("gpt-realtime-2.1-mini"), STANDARD("gpt-realtime-2.1");

        private final String id;

        Model(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        @Override
        public String toString() {
            return id;
        }
    }

    public enum Voice {
        MARIN("marin"), CEDAR("cedar");

        private final String id;

        Voice(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        @Override
        public String toString() {
            return id;
        }
    }

    public enum Mode {
        AUDIO("Audio", "audio"), TEXT("Text", "text");

        private final String label;
        private final String modality;

        Mode(String label, String modality) {
            this.label = label;
            this.modality = modality;
        }

        String modality() {
            return modality;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public TurnDetection effectiveTurnDetection() {
        return mode == Mode.AUDIO ? turnDetection : TurnDetection.MANUAL;
    }

    public enum TurnDetection {
        MANUAL("Push to talk", null), SERVER_VAD("Server VAD", "server_vad"),
        SEMANTIC_VAD("Semantic VAD", "semantic_vad");

        private final String label;
        private final String type;

        TurnDetection(String label, String type) {
            this.label = label;
            this.type = type;
        }

        public boolean automatic() {
            return type != null;
        }

        String type() {
            return type;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public enum Preset {
        FREE_CONVERSATION(RoleDefinition.FREE_CONVERSATION),
        ENGLISH_COACH(RoleDefinition.ENGLISH_COACH),
        RESTRICTED_INTERVIEWER(RoleDefinition.RESTRICTED_INTERVIEWER),
        COMIC_CREATOR_COACH(RoleDefinition.COMIC_CREATOR_COACH);

        private final RoleDefinition role;

        Preset(RoleDefinition role) {
            this.role = role;
        }

        public RoleDefinition role() {
            return role;
        }

        public String instructions() {
            return role.instructions();
        }

        @Override
        public String toString() {
            return role.toString();
        }
    }

    public enum ToolPreset {
        DEMO_COUNTER("Demo counter"), TOY_WORKSPACE("Toy workspace and themes"), NONE("No tools");

        private final String label;

        ToolPreset(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    @Override
    public String toString() {
        return "SessionSettings[model=" + model + ", voice=" + voice + ", mode=" + mode + "]";
    }
}
