package io.github.stevdrey.realtimevoicelab.realtime;

import static io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Direction.*;
import static io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Kind.*;
import static io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

class StoryboardTest {
    private final Storyboard story = new Storyboard();

    @Test
    void keepsSiblingOrderAndStableReferencesAcrossRevisionsAndUndo() {
        long fox = seed(CHARACTER, 0, "Paper fox");
        long moon = seed(SCENE, 0, "Moon garden");
        long cave = seed(SCENE, 0, "Crystal cave");
        long first = seed(PANEL, moon, "A lantern goes out");
        long middle = seed(PANEL, moon, "A fox finds a star");
        long other = seed(PANEL, cave, "A bat brings a map");
        long last = seed(PANEL, moon, "The garden shines");

        var outline = story.state();
        assertFalse(outline.canUndo());
        assertEquals(APPLIED, edit(new Storyboard.Add(DIALOGUE, middle, fox, "Look!")));
        long line = story.state().items().getLast().id();
        assertEquals(APPLIED, edit(new Storyboard.Add(DIALOGUE, middle, fox, "A star!")));
        assertEquals(APPLIED, edit(new Storyboard.Move(line, LATER)));
        assertEquals(List.of("A star!", "Look!"), texts(DIALOGUE, middle));
        assertEquals(APPLIED, edit(new Storyboard.Move(middle, EARLIER)));
        assertEquals(APPLIED, edit(new Storyboard.Move(cave, EARLIER)));
        assertEquals(APPLIED, edit(new Storyboard.Revise(fox, 0, "Kite fox")));
        assertEquals(List.of(cave, moon), ids(SCENE, 0));
        assertEquals(List.of(middle, first, last), ids(PANEL, moon));
        assertEquals(List.of(other), ids(PANEL, cave));
        assertEquals(fox, story.state().siblings(DIALOGUE, middle).getLast().speakerId());

        var revised = story.state();
        for (int n = 0; n < 6; n++) {
            assertEquals(APPLIED, edit(new Storyboard.Undo()));
        }
        assertTrue(story.state().revision() > revised.revision());
        assertEquals(outline.items(), story.state().items());
        assertFalse(story.state().canUndo());
        assertThrows(UnsupportedOperationException.class, () -> story.state().items().clear());
        assertEquals(APPLIED, edit(new Storyboard.Add(DIALOGUE, middle, fox, "I found it!")));
        assertTrue(story.state().items().getLast().id() > line);
    }

    @Test
    void rejectsInconsistentEditsAtomicallyAndPreservesUndo() {
        long fox = seed(CHARACTER, 0, "Paper fox");
        long moon = seed(SCENE, 0, "Moon garden");
        long panel = seed(PANEL, moon, "A lantern goes out");
        assertRejected(REQUIRED_ITEM, new Storyboard.Remove(fox));
        assertRejected(INVALID_TARGET, new Storyboard.Add(PANEL, fox, 0, "The lantern flickers"));
        assertRejected(INVALID_TARGET, new Storyboard.Add(DIALOGUE, moon, fox, "Hello!"));
        assertRejected(INVALID_SPEAKER, new Storyboard.Add(DIALOGUE, panel, moon, "Hello!"));
        assertRejected(INVALID_SPEAKER, new Storyboard.Revise(panel, fox, "Hello!"));
        assertRejected(INVALID_TEXT, new Storyboard.Revise(panel, 0, "  "));
        assertRejected(INVALID_TEXT, new Storyboard.Revise(panel, 0, "x".repeat(Storyboard.MAX_STORED_CHARS + 1)));
        assertRejected(NO_CHANGE, new Storyboard.Revise(panel, 0, "A lantern goes out"));
        assertRejected(DUPLICATE_CHARACTER, new Storyboard.Add(CHARACTER, 0, 0, "PAPER FOX"));
        assertRejected(DUPLICATE_CHARACTER, new Storyboard.Add(CHARACTER, 0, 0, "Ｐａｐｅｒ fox"));
        assertRejected(DUPLICATE_CHARACTER, new Storyboard.Add(CHARACTER, 0, 0, "Paper\u200B fox "));
        assertRejected(INVALID_ORDER, new Storyboard.Move(panel, EARLIER));
        assertRejected(NO_UNDO, new Storyboard.Undo());

        assertEquals(APPLIED, edit(new Storyboard.Add(DIALOGUE, panel, fox, "Hello!")));
        assertRejected(HAS_DEPENDENTS, new Storyboard.Remove(fox));
        assertRejected(HAS_DEPENDENTS, new Storyboard.Remove(moon));
        assertRejected(HAS_DEPENDENTS, new Storyboard.Remove(panel));
        long line = story.state().items().getLast().id();
        assertEquals(APPLIED, edit(new Storyboard.Remove(line)));
        assertTrue(texts(DIALOGUE, panel).isEmpty());
        assertEquals(APPLIED, edit(new Storyboard.Undo()));
        assertEquals(List.of(line), ids(DIALOGUE, panel));
    }

    @Test
    void boundsTheDraftAndKeepsOnlyRecentUndoSnapshots() {
        seed(CHARACTER, 0, "Paper fox");
        long moon = seed(SCENE, 0, "Moon garden");
        for (int n = 2; n < Storyboard.MAX_ITEMS; n++) {
            assertEquals(APPLIED, edit(new Storyboard.Add(PANEL, moon, 0, "Panel " + n)));
        }
        assertRejected(LIMIT, new Storyboard.Add(PANEL, moon, 0, "Another panel"));
        for (int n = 0; n < Storyboard.MAX_UNDO; n++) {
            assertEquals(APPLIED, edit(new Storyboard.Undo()));
        }
        assertRejected(NO_UNDO, new Storyboard.Undo());
        assertEquals(Storyboard.MAX_ITEMS - Storyboard.MAX_UNDO, story.state().items().size());
    }

    private long seed(Storyboard.Kind kind, long parent, String text) {
        assertEquals(APPLIED, story.seed(new Storyboard.Add(kind, parent, 0, text)));
        return story.state().items().getLast().id();
    }

    private Storyboard.Outcome edit(Storyboard.Edit edit) {
        return story.revise(edit, edit instanceof Storyboard.TextEdit text ? text.text() : null);
    }

    private List<String> texts(Storyboard.Kind kind, long parent) {
        return story.state().siblings(kind, parent).stream().map(Storyboard.Item::text).toList();
    }

    private List<Long> ids(Storyboard.Kind kind, long parent) {
        return story.state().siblings(kind, parent).stream().map(Storyboard.Item::id).toList();
    }

    private void assertRejected(Storyboard.Outcome expected, Storyboard.Edit edit) {
        var before = story.state();
        assertEquals(expected, edit(edit));
        assertSame(before, story.state());
    }
}
