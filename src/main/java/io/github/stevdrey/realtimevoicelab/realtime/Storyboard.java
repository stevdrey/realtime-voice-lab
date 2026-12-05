package io.github.stevdrey.realtimevoicelab.realtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/** In-memory story and bounded revision history, owned by one Comic Creator activation. */
public final class Storyboard {
    public static final int MAX_TEXT_CHARS = 240;
    /** Redaction placeholders can lengthen reviewed text beyond the raw input limit. */
    public static final int MAX_STORED_CHARS = 512;
    private static final long MAX_ID = Long.MAX_VALUE - 1;
    static final int MAX_ITEMS = 64;
    static final int MAX_UNDO = 20;

    public enum Kind {
        CHARACTER, SCENE, PANEL, DIALOGUE
    }

    public sealed interface Item permits Character, Scene, Panel, Dialogue {
        long id();

        String text();

        default long parentId() {
            return 0;
        }

        default long speakerId() {
            return 0;
        }

        default Kind kind() {
            return switch (this) {
                case Character ignored -> Kind.CHARACTER;
                case Scene ignored -> Kind.SCENE;
                case Panel ignored -> Kind.PANEL;
                case Dialogue ignored -> Kind.DIALOGUE;
            };
        }
    }

    public record Character(long id, String text) implements Item {}
    public record Scene(long id, String text) implements Item {}
    public record Panel(long id, long parentId, String text) implements Item {}
    public record Dialogue(long id, long parentId, long speakerId, String text) implements Item {}

    /** The operator-selected story content, with no session or revision history. */
    public record Project(List<Item> items) {
        public Project {
            items = List.copyOf(items);
            if (items.isEmpty() || items.size() > MAX_ITEMS) {
                throw new IllegalArgumentException("Invalid story size");
            }
            var byId = new HashMap<Long, Item>();
            var characters = new ArrayList<String>();
            for (var item : items) {
                if (item.id() <= 0 || item.id() > MAX_ID || !validText(item.text())
                        || byId.putIfAbsent(item.id(), item) != null) {
                    throw new IllegalArgumentException("Invalid story item");
                }
                if (item instanceof Character) {
                    var name = characterName(item.text());
                    if (characters.stream().anyMatch(name::equalsIgnoreCase)) {
                        throw new IllegalArgumentException("Duplicate story character");
                    }
                    characters.add(name);
                }
            }
            for (var item : items) {
                boolean linked = switch (item) {
                    case Character ignored -> true;
                    case Scene ignored -> true;
                    case Panel panel -> byId.get(panel.parentId()) instanceof Scene;
                    case Dialogue line -> byId.get(line.parentId()) instanceof Panel
                            && byId.get(line.speakerId()) instanceof Character;
                };
                if (!linked) {
                    throw new IllegalArgumentException("Invalid story reference");
                }
            }
        }

        public boolean hasScenes() {
            return items.stream().anyMatch(Scene.class::isInstance);
        }
    }

    /** Items are ordered among siblings. Root items have a parent ID of zero. */
    public record State(long revision, List<Item> items, boolean canUndo) {
        public State {
            items = List.copyOf(items);
        }

        public List<Item> siblings(Kind kind, long parentId) {
            return items.stream().filter(item -> item.kind() == kind && item.parentId() == parentId).toList();
        }
    }

    public sealed interface Edit permits TextEdit, Move, Remove, Undo {}

    public sealed interface TextEdit extends Edit permits Add, Revise {
        long speakerId();
        String text();
    }

    public record Add(Kind kind, long parentId, long speakerId, String text) implements TextEdit {}
    public record Revise(long id, long speakerId, String text) implements TextEdit {}

    public enum Direction { EARLIER, LATER }

    public record Move(long id, Direction direction) implements Edit {}
    public record Remove(long id) implements Edit {}
    public record Undo() implements Edit {}

    public enum Outcome {
        APPLIED(""),
        INVALID_TEXT("Use a short, made-up story detail."),
        WITHHELD("That detail was kept private. Try a different made-up detail."),
        REVIEW_UNAVAILABLE("The story check didn't finish. Try saving again."),
        INVALID_TARGET("Select an existing character, scene, panel, or line."),
        INVALID_SPEAKER("Choose a character to speak this line."),
        DUPLICATE_CHARACTER("Give each character a different description."),
        REQUIRED_ITEM("Keep at least one character and one scene."),
        HAS_DEPENDENTS("Remove its panels or lines before removing this item."),
        INVALID_ORDER("That item is already at the edge of its group."),
        LIMIT("The storyboard has reached its item limit."),
        NO_CHANGE("The story already has that detail."),
        NO_UNDO("There are no revisions to undo.");

        private final String feedback;

        Outcome(String feedback) {
            this.feedback = feedback;
        }

        public String feedback() {
            return feedback;
        }
    }

    private final ArrayDeque<List<Item>> undo = new ArrayDeque<>();
    private State current = new State(0, List.of(), false);
    private long nextId = 1;

    State state() {
        return current;
    }

    void restore(Project project) {
        undo.clear();
        current = new State(current.revision() + 1, project.items(), false);
        nextId = project.items().stream().mapToLong(Item::id).max().orElseThrow() + 1;
    }

    boolean targetsCharacter(TextEdit edit) {
        return switch (edit) {
            case Add add -> add.kind() == Kind.CHARACTER;
            case Revise revise -> find(revise.id()) instanceof Character;
        };
    }

    Outcome seed(Add add) {
        return apply(add, add.text(), false);
    }

    Outcome revise(Edit edit, String reviewedText) {
        return apply(edit, reviewedText, true);
    }

    private Outcome apply(Edit edit, String text, boolean undoable) {
        if (edit instanceof Undo) {
            if (undo.isEmpty()) {
                return Outcome.NO_UNDO;
            }
            current = new State(current.revision() + 1, undo.removeLast(), !undo.isEmpty());
            return Outcome.APPLIED;
        }
        var candidate = new ArrayList<>(current.items());
        var outcome = switch (edit) {
            case Add add -> add(candidate, add, text);
            case Revise revise -> revise(candidate, revise, text);
            case Move move -> move(candidate, move);
            case Remove remove -> remove(candidate, remove);
            case null -> Outcome.INVALID_TARGET;
            case Undo ignored -> throw new IllegalStateException("Undo is handled before applying edits");
        };
        if (outcome != Outcome.APPLIED) {
            return outcome;
        }
        if (undoable) {
            if (undo.size() == MAX_UNDO) {
                undo.removeFirst();
            }
            undo.addLast(current.items());
        }
        if (edit instanceof Add) {
            nextId++;
        }
        current = new State(current.revision() + 1, candidate, !undo.isEmpty());
        return Outcome.APPLIED;
    }

    private Outcome add(List<Item> items, Add add, String text) {
        if (add.kind() == null || !validParent(add.kind(), add.parentId())) {
            return Outcome.INVALID_TARGET;
        }
        if (items.size() >= MAX_ITEMS || nextId > MAX_ID) {
            return Outcome.LIMIT;
        }
        var outcome = validateText(add.kind(), nextId, add.speakerId(), text);
        if (outcome == Outcome.APPLIED) {
            items.add(newItem(add.kind(), nextId, add.parentId(), add.speakerId(), text));
        }
        return outcome;
    }

    private Outcome revise(List<Item> items, Revise revise, String text) {
        var item = find(revise.id());
        if (item == null) {
            return Outcome.INVALID_TARGET;
        }
        var outcome = validateText(item.kind(), item.id(), revise.speakerId(), text);
        if (outcome != Outcome.APPLIED) {
            return outcome;
        }
        var replacement = newItem(item.kind(), item.id(), item.parentId(), revise.speakerId(), text);
        if (item.equals(replacement)) {
            return Outcome.NO_CHANGE;
        }
        items.set(items.indexOf(item), replacement);
        return Outcome.APPLIED;
    }

    private Outcome move(List<Item> items, Move move) {
        var item = find(move.id());
        if (item == null) {
            return Outcome.INVALID_TARGET;
        }
        if (move.direction() == null) {
            return Outcome.INVALID_ORDER;
        }
        var siblings = current.siblings(item.kind(), item.parentId());
        int neighbor = siblings.indexOf(item) + (move.direction() == Direction.EARLIER ? -1 : 1);
        if (neighbor < 0 || neighbor >= siblings.size()) {
            return Outcome.INVALID_ORDER;
        }
        Collections.swap(items, items.indexOf(item), items.indexOf(siblings.get(neighbor)));
        return Outcome.APPLIED;
    }

    private Outcome remove(List<Item> items, Remove remove) {
        var item = find(remove.id());
        if (item == null) {
            return Outcome.INVALID_TARGET;
        }
        if (items.stream().anyMatch(other -> other.parentId() == item.id() || other.speakerId() == item.id())) {
            return Outcome.HAS_DEPENDENTS;
        }
        if ((item instanceof Character || item instanceof Scene)
                && current.siblings(item.kind(), item.parentId()).size() == 1) {
            return Outcome.REQUIRED_ITEM;
        }
        items.remove(item);
        return Outcome.APPLIED;
    }

    private boolean validParent(Kind kind, long parentId) {
        return switch (kind) {
            case CHARACTER, SCENE -> parentId == 0;
            case PANEL -> find(parentId) instanceof Scene;
            case DIALOGUE -> find(parentId) instanceof Panel;
        };
    }

    private Outcome validateText(Kind kind, long id, long speakerId, String text) {
        if (!validText(text)) {
            return Outcome.INVALID_TEXT;
        }
        if (kind == Kind.DIALOGUE ? !(find(speakerId) instanceof Character) : speakerId != 0) {
            return Outcome.INVALID_SPEAKER;
        }
        if (kind == Kind.CHARACTER) {
            var name = characterName(text);
            if (current.siblings(kind, 0).stream()
                    .anyMatch(item -> item.id() != id && characterName(item.text()).equalsIgnoreCase(name))) {
                return Outcome.DUPLICATE_CHARACTER;
            }
        }
        return Outcome.APPLIED;
    }

    private static boolean validText(String text) {
        return text != null && !text.isBlank() && text.length() <= MAX_STORED_CHARS;
    }

    private static String characterName(String text) {
        return ComicConversation.canonical(text);
    }

    Item find(long id) {
        return current.items().stream().filter(item -> item.id() == id).findFirst().orElse(null);
    }

    private Item newItem(Kind kind, long id, long parentId, long speakerId, String text) {
        return switch (kind) {
            case CHARACTER -> new Character(id, text);
            case SCENE -> new Scene(id, text);
            case PANEL -> new Panel(id, parentId, text);
            case DIALOGUE -> new Dialogue(id, parentId, speakerId, text);
        };
    }
}
