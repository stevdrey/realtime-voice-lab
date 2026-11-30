package io.github.stevdrey.realtimevoicelab.realtime;

import io.github.stevdrey.realtimevoicelab.realtime.RoleDefinition.WorkspaceCapability;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.ToolPreset;

/** One activation of a role. RealtimeSession owns it under the session monitor. */
final class RoleSession {
    private final RoleDefinition definition;
    private final ToolPreset toolPreset;
    private ComicConversation comic;
    private boolean cancelled;
    ConversationTurn lastRedirect;

    RoleSession(SessionSettings settings) {
        definition = settings.role();
        toolPreset = settings.toolPreset();
        if (definition.localConversation()) {
            comic = new ComicConversation();
        }
    }

    RoleDefinition definition() {
        return definition;
    }

    ToolPreset toolPreset() {
        return toolPreset;
    }

    WorkspaceCapability workspaceCapability() {
        return definition.workspaceCapability(toolPreset);
    }

    ComicConversation comic() {
        return comic;
    }

    boolean cancelled() {
        return cancelled;
    }

    void cancel() {
        cancelled = true;
        lastRedirect = null;
        comic = null;
    }
}
