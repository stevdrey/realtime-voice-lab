package io.github.stevdrey.realtimevoicelab.realtime;

import java.util.List;
import java.util.Optional;

/** Applies the same context-free review before saving a story and before restoring it. */
public final class StoryProjectPrivacy {
    private StoryProjectPrivacy() {}

    /** Returns the type of the first rejected item while keeping its text private. */
    public static Optional<Storyboard.Kind> firstRejectedKind(Storyboard.Project project) {
        return project.items().stream().filter(item -> !accepts(item)).findFirst().map(Storyboard.Item::kind);
    }

    /** Child memory has no character context. Reject private details instead of saving a redacted copy. */
    public static boolean acceptsMemory(String text) {
        var cased = ComicConversation.reviewableText(text, Storyboard.MAX_TEXT_CHARS);
        if (cased == null || ComicConversation.hasPrivateDetails(cased)) {
            return false;
        }
        var input = new ComicPrivacy.Input(cased, List.of(), ComicPrivacy.Language.detect(cased), false);
        var result = ComicPrivacyWorker.reviewRules(input);
        return !result.withheld() && result.text().equals(cased);
    }

    private static boolean accepts(Storyboard.Item item) {
        var cased = ComicConversation.reviewableText(item.text().strip(), Storyboard.MAX_STORED_CHARS);
        if (cased == null) {
            return false;
        }
        var text = ComicPrivacy.withoutRedactedDisclosures(cased);
        var context = item.kind() == Storyboard.Kind.CHARACTER ? ComicConversation.FICTIONAL_CHARACTER
                : List.<ComicPrivacy.Turn>of();
        var input = new ComicPrivacy.Input(text, context, ComicPrivacy.Language.detect(text),
                ComicConversation.hasPrivateDetails(text));
        var result = ComicPrivacyWorker.reviewProjectItem(input, item.kind());
        return !result.withheld() && result.text().equals(text);
    }
}
