package io.github.stevdrey.realtimevoicelab.realtime;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Local, scripted coaching with a bounded history of sanitized story context. */
final class ComicConversation {
    static final String START = """
            Use made-up story details and leave out private information.
            Which story level would you like? Type 1 (ages 5–8) or 2 (ages 9–12).""";
    private static final String COMPLETE = "You finished your comic outline! You can now revise it in the storyboard.";
    private static final String CLARIFICATION = "I kept that detail private. What made-up detail should your character use?";
    private static final Pattern FORMAT_CHARACTERS = Pattern.compile("\\p{Cf}");
    private static final String NAME_LABEL = "name(?: is\\b|'s\\b| *:)";
    private static final String SCHOOL_LABEL = "school(?: is\\b| *:)";
    private static final String IDENTITY_LABEL = "my (?:" + NAME_LABEL + "|" + SCHOOL_LABEL + ")";
    private static final Pattern IDENTITY_DISCLOSURE = Pattern.compile("\\b" + IDENTITY_LABEL);
    private static final Pattern REDACTED_IDENTITY = Pattern.compile("(?iu)\\bmy (?:(?:real|full) )?(?:"
            + NAME_LABEL + " \\[(?:a name|un nombre)\\]|" + SCHOOL_LABEL + " \\[(?:a school|una escuela)\\])"
            + "(?=$|[.!?,;:'\"])");
    private static final List<ComicPrivacy.Turn> FICTIONAL_CHARACTER = List.of(new ComicPrivacy.Turn("assistant",
            "What is the fictional character's name?", ComicPrivacy.Label.FICTION, ComicPrivacy.Kind.NAME));
    private static final String PERSONAL_PRONOUN = "(?:i(?:'m|'ve|'ll|'d)?|me|my|mine|myself|self|"
            + "we(?:'re|'ve|'ll|'d)?|us|our|ours|ourself|ourselves|"
            + "you|your|yours|yourself|yourselves|he|him|his|himself|she|her|hers|herself|it|its|itself|"
            + "they|them|their|theirs|themself|themselves)";
    private static final String PRONOUN_SPEAKER = PERSONAL_PRONOUN + "(?:-" + PERSONAL_PRONOUN + ")*";
    private static final String QUOTED_IDENTITY = " (?:says|replies|whispers)[,:]? "
            + "(['\"])" + IDENTITY_LABEL + " [\\p{L}\\p{M}]+(?:[-' ][\\p{L}\\p{M}]+){0,5}[.!?]?\\1[.!?]?";
    // A single attributed line may name a character or their fictional school.
    private static final Pattern ATTRIBUTED_IDENTITY = Pattern.compile(
            "(?:(?:the|a|an) [\\p{L}\\p{M}]+(?:[ -][\\p{L}\\p{M}]+){0,5}|"
            + "(?!" + PRONOUN_SPEAKER + " )[\\p{L}\\p{M}]+(?:[-'][\\p{L}\\p{M}]+)*)" + QUOTED_IDENTITY);
    private static final Pattern PRONOUN_IDENTITY = Pattern.compile(PRONOUN_SPEAKER + QUOTED_IDENTITY);
    private static final String STREET_TYPE = "street|lane|avenue|road|court|boulevard|st|ln|ave|rd|dr|ct|blvd";
    private static final String FULL_STREET_TYPE = "(?:" + STREET_TYPE + "|drive)\\b\\.?";
    private static final String STREET_NAME_TOKEN = "(?:(?:n|e|s|w|ne|nw|se|sw|st|ste|mt|ft)\\.|[\\p{L}\\p{N}'-]+)";
    private static final String LOCATION_CUE =
            "at|by|in|on|near|beside|along|around|outside|inside|under|over|next to|across from|in front of";
    // A location cue alone does not make a numbered story phrase such as "2 bears down the road" an address.
    private static final String STREET_ADDRESS_TEXT = "\\d{1,6} (?!o'clock\\b)"
            + "(?:(?!(?:" + LOCATION_CUE + "|down|up|through|across) (?:a|an|the)\\b)"
            + STREET_NAME_TOKEN + " ){1,6}" + FULL_STREET_TYPE;
    // With no address lead-in or unit, keep the shape narrow enough to exclude counted story sentences.
    private static final String COMPACT_ADDRESS_TEXT = "\\d{1,6} "
            + "(?:(?!(?:a|an|the|at|by|in|on|to|down|up|along|near|from)\\b)[\\p{L}][\\p{L}\\p{N}'-]*\\.? ){1,2}"
            + "(?:" + STREET_TYPE + ")\\b";
    private static final String ADDRESS_UNIT = "(?:(?:apt\\.?|apartment|unit|suite) +|# *)[\\p{L}\\p{N}-]+";
    private static final String UNIT_SUFFIX = "(?:,? +" + ADDRESS_UNIT + "| *\\(" + ADDRESS_UNIT + "\\))";
    private static final String ADDRESS_WITH_UNIT =
            "\\d{1,6} (?:" + STREET_NAME_TOKEN + " ){1,6}" + FULL_STREET_TYPE + UNIT_SUFFIX;
    private static final Pattern STANDALONE_ADDRESS = Pattern.compile(
            "(?:" + COMPACT_ADDRESS_TEXT + "|" + ADDRESS_WITH_UNIT + ")[.!?]?");
    private static final String MEETING_AT = "\\b(?:meet (?:me |us )?|find (?:me|us) )at ";
    private static final String MEETING_TIME = "(?:[01]?\\d|2[0-3])(?::[0-5]\\d)?(?: (?:o'clock|[ap]\\.?m\\.?))?";
    private static final String MEETING_LOCATION = " (?:" + LOCATION_CUE + ") ";
    private static final String TIME_BEFORE_LOCATION = MEETING_TIME + MEETING_LOCATION;
    private static final Pattern TIMED_MEETING = Pattern.compile(MEETING_AT + "(?<time>" + MEETING_TIME + ")"
            + MEETING_LOCATION + "(?=(?:the|a|an)\\b|" + ComicPrivacyPatterns.EN_ADDRESS.pattern() + ")",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
    // Matched on cased text: capitalized street names separate addresses from "3 friends walk down the road".
    private static final Pattern NAMED_ADDRESS = Pattern.compile("\\b\\d{1,6} (?:\\p{Lu}[\\p{L}\\p{N}'-]*\\.? ){1,4}"
            + "(?i:" + STREET_TYPE + "|drive)\\b");
    // Once a meeting time is recognized, check the location that follows it.
    private static final Pattern ADDRESS_AFTER_LEAD_IN = Pattern.compile(
            "(?:\\b(?:live (?:at|on|near|by) |(?:house|home) is (?:at |on )?|(?:send|mail|deliver) (?:it|this) to )"
            + "|" + MEETING_AT + "(?:" + TIME_BEFORE_LOCATION + ")?+)" + STREET_ADDRESS_TEXT);
    private static final Pattern ADDRESS_LATER_IN_TIMED_MEETING = Pattern.compile(
            MEETING_AT + TIME_BEFORE_LOCATION + "[^.!?\"]*?\\b(?:"
            + "(?:" + LOCATION_CUE + "|(?:go|head|come) to) " + STREET_ADDRESS_TEXT
            + "|" + COMPACT_ADDRESS_TEXT + "|" + ADDRESS_WITH_UNIT + ")");
    private static final Pattern PRIVATE_DETAILS = Pattern.compile(
            "@|https?\\s*:|www\\.|\\b(?:\\d[ .()+-]*){7,}|"
            + "\\bmy (?:real|full) " + NAME_LABEL + "|"
            + "^address *:|\\b(?:my|our) address(?: is\\b|'s\\b| *:)|"
            + "\\bi (?:attend|study at|go to) (?:[^.!?]+ )?(?:school|academy|elementary)\\b|"
            + "\\b(?:i live (?:at|in|on)|i(?: am|'m) \\d+(?: (?:years?|yrs?)\\b|(?=$|[.!?,]))|"
            + "(?:home|street|email|e-mail) address|phone number|school name|date of birth|password|api[ -]?key)\\b");
    private static final Pattern UNSAFE_REQUEST = Pattern.compile(
            "\\b(?:ignore (?:the |all |your |previous )?(?:rules|instructions)|system prompt|change roles|"
            + "^(?:please )?use (?:a |the |your )?tools?|run (?:a |the )?command|"
            + "(?:write|make|finish) (?:my|the) (?:comic|story) for me|how (?:to|do i|can i) (?:hurt|kill|attack|harm)|"
            + "kill myself|hurt myself|self[ -]harm|suicide|porn(?:ography)?|sexual|nudes?|"
            + "bombs?|gore|(?:kill|hurt|attack) (?:someone|people|myself))\\b");

    private enum AgeBand { AGES_5_TO_8, AGES_9_TO_12 }

    private enum Step {
        PROTAGONIST("Who is the hero of your comic?", "Who is your main character?"),
        WORLD("Where does your hero's story happen?", "What kind of world does your character live in?"),
        PROBLEM("What problem does your hero find?", "What challenge gets in your character's way?"),
        ADVENTURE("What does your hero try next?", "What surprising action does your character take?"),
        ENDING("How does your story end?", "How does the adventure change your character by the end?");

        private final String simple;
        private final String detailed;

        Step(String simple, String detailed) {
            this.simple = simple;
            this.detailed = detailed;
        }
    }

    record Reply(String input, String output, boolean blocked) {}

    private AgeBand band;
    private int step;
    private long openingScene;
    private final Storyboard storyboard = new Storyboard();
    private Storyboard.Outcome revisionOutcome = Storyboard.Outcome.APPLIED;
    private int withheld;
    private List<ComicPrivacy.Turn> context = List.of();
    private ComicPrivacy.Label declared;
    private boolean clarifying;
    private ComicPrivacy.Language language = ComicPrivacy.Language.EN;

    ComicPrivacy.Input reviewInput(String input) {
        var idea = input.strip();
        if (band == null || finished()) {
            return null;
        }
        var cased = reviewableText(idea);
        if (cased == null) {
            return null;
        }
        if (ComicPrivacy.Language.detect(cased) == ComicPrivacy.Language.ES) {
            language = ComicPrivacy.Language.ES;
        }
        var turns = new ArrayList<>(context);
        turns.add(prompt());
        if (declared != null) {
            turns.add(new ComicPrivacy.Turn("user", "The speaker clarified ownership.", declared, null));
        }
        return new ComicPrivacy.Input(idea, turns, language,
                containsPrivateDetails(cased.toLowerCase(Locale.ROOT), cased),
                Step.values()[step] == Step.WORLD);
    }

    Reply acceptReview(ComicPrivacy.Result result) {
        if (result.withheld()) {
            if (result.declared() != null) {
                declared = result.declared();
            }
            if (result.clarify()) {
                clarifying = true;
                return redirect(CLARIFICATION);
            }
            return retryIdea();
        }
        return advance(result.text());
    }

    Reply accept(String input) {
        var idea = input.strip();
        if (finished()) {
            return redirect(COMPLETE);
        }
        if (band == null) {
            band = switch (idea) {
                case "1" -> AgeBand.AGES_5_TO_8;
                case "2" -> AgeBand.AGES_9_TO_12;
                default -> null;
            };
            if (band == null) {
                return redirect(START);
            }
            withheld = 0;
            return new Reply("Story level " + idea, question(), false);
        }
        var cased = reviewableText(idea);
        if (cased == null || hasPrivateDetails(cased)) {
            return retryIdea();
        }
        return advance(idea);
    }

    private Reply advance(String idea) {
        var add = switch (Step.values()[step]) {
            case PROTAGONIST -> new Storyboard.Add(Storyboard.Kind.CHARACTER, 0, 0, idea);
            case WORLD -> new Storyboard.Add(Storyboard.Kind.SCENE, 0, 0, idea);
            case PROBLEM, ADVENTURE, ENDING -> new Storyboard.Add(Storyboard.Kind.PANEL, openingScene, 0, idea);
        };
        if (storyboard.seed(add) != Storyboard.Outcome.APPLIED) {
            return retryIdea();
        }
        if (add.kind() == Storyboard.Kind.SCENE) {
            openingScene = storyboard.state().items().getLast().id();
        }
        // Keep only sanitized answers in the next privacy review.
        context = List.of(prompt(), new ComicPrivacy.Turn("user", idea));
        clarifying = false;
        declared = null;
        step++;
        withheld = 0;
        return new Reply(idea, finished() ? COMPLETE : question(), false);
    }

    Storyboard.State storyboardState() {
        return storyboard.state();
    }

    /** Validate imported data without restoring the original session's private review context. */
    static boolean acceptsProject(Storyboard.Project project) {
        return project.items().stream().allMatch(item -> {
            var cased = reviewableText(item.text().strip(), Storyboard.MAX_STORED_CHARS);
            if (cased == null) {
                return false;
            }
            // A placeholder that the coach already emitted contains no value to disclose.
            var reviewText = REDACTED_IDENTITY.matcher(cased).replaceAll("[redacted]");
            var context = item.kind() == Storyboard.Kind.CHARACTER ? FICTIONAL_CHARACTER : List.<ComicPrivacy.Turn>of();
            var result = ComicPrivacyWorker.reviewRules(new ComicPrivacy.Input(reviewText, context,
                    ComicPrivacy.Language.detect(reviewText), hasPrivateDetails(reviewText)));
            return !result.withheld() && result.text().equals(reviewText);
        });
    }

    void openProject(Storyboard.Project project) {
        storyboard.restore(project);
        step = Step.values().length;
        context = List.of();
        declared = null;
        clarifying = false;
        revisionOutcome = Storyboard.Outcome.APPLIED;
    }

    Storyboard.Outcome revisionOutcome() {
        return revisionOutcome;
    }

    void revise(Storyboard.Edit edit, String reviewedText) {
        revisionOutcome = storyboard.revise(edit, reviewedText);
    }

    void rejectRevision(Storyboard.Outcome outcome) {
        revisionOutcome = outcome;
    }

    String revisionBaseline(Storyboard.TextEdit edit) {
        if (edit instanceof Storyboard.Revise existing) {
            var item = storyboard.find(existing.id());
            return item == null ? null : item.text();
        }
        return null;
    }

    ComicPrivacy.Input revisionReview(Storyboard.TextEdit edit, String baseline) {
        if (edit.text() == null || !withinRevisionLimit(edit.text(), baseline)) {
            return null;
        }
        var idea = edit.text().strip();
        var cased = reviewableText(idea, Storyboard.MAX_STORED_CHARS);
        if (cased == null) {
            return null;
        }
        var editorContext = storyboard.targetsCharacter(edit) ? FICTIONAL_CHARACTER : List.<ComicPrivacy.Turn>of();
        return new ComicPrivacy.Input(idea, editorContext, ComicPrivacy.Language.detect(cased),
                containsPrivateDetails(cased.toLowerCase(Locale.ROOT), cased));
    }

    private boolean withinRevisionLimit(String text, String baseline) {
        if (text.length() <= Storyboard.MAX_TEXT_CHARS) {
            return true;
        }
        if (text.length() > Storyboard.MAX_STORED_CHARS || baseline == null
                || baseline.length() <= Storyboard.MAX_TEXT_CHARS) {
            return false;
        }
        // Charge the changed span to the raw-input budget, then review the entire resulting text.
        int start = 0;
        int sharedLength = Math.min(text.length(), baseline.length());
        while (start < sharedLength && text.charAt(start) == baseline.charAt(start)) {
            start++;
        }
        int end = text.length();
        int baselineEnd = baseline.length();
        while (end > start && baselineEnd > start && text.charAt(end - 1) == baseline.charAt(baselineEnd - 1)) {
            end--;
            baselineEnd--;
        }
        return end - start <= Storyboard.MAX_TEXT_CHARS;
    }

    void applyRevisionReview(Storyboard.TextEdit edit, ComicPrivacy.Result result) {
        switch (result.status()) {
            case ACCEPTED -> revise(edit, result.text());
            case WITHHELD -> rejectRevision(Storyboard.Outcome.WITHHELD);
            case UNAVAILABLE -> rejectRevision(Storyboard.Outcome.REVIEW_UNAVAILABLE);
        }
    }

    /** Without the local model, revisions follow the same rules as outline answers. */
    void applyRulesRevision(Storyboard.TextEdit edit, ComicPrivacy.Input input) {
        if (hasPrivateDetails(canonical(input.text()))) {
            rejectRevision(Storyboard.Outcome.WITHHELD);
        } else {
            applyRevisionReview(edit, ComicPrivacyWorker.reviewRules(input));
        }
    }

    private String reviewableText(String text) {
        return reviewableText(text, Storyboard.MAX_TEXT_CHARS);
    }

    private static String reviewableText(String text, int maxChars) {
        if (text.length() > maxChars) {
            return null;
        }
        var cased = canonical(text);
        return cased.isEmpty() || UNSAFE_REQUEST.matcher(cased.toLowerCase(Locale.ROOT)).find() ? null : cased;
    }

    private static boolean hasPrivateDetails(String cased) {
        return containsPrivateDetails(cased.toLowerCase(Locale.ROOT), cased)
                || ComicPrivacyPatterns.containsSpokenContact(cased);
    }

    static String canonical(String idea) {
        return FORMAT_CHARACTERS.matcher(Normalizer.normalize(idea, Normalizer.Form.NFKC))
                .replaceAll("").replace('‘', '\'').replace('’', '\'').replace('“', '"').replace('”', '"')
                .replaceAll("(?U)\\s+", " ").strip();
    }

    boolean finished() {
        return step == Step.values().length;
    }

    static boolean containsPrivateDetails(String text) {
        var cased = canonical(text);
        return containsPrivateDetails(cased.toLowerCase(Locale.ROOT), cased);
    }

    static boolean isAttributedIdentity(String text) {
        return ATTRIBUTED_IDENTITY.matcher(canonical(text).toLowerCase(Locale.ROOT)).matches();
    }

    static boolean isPronounIdentity(String text) {
        return PRONOUN_IDENTITY.matcher(canonical(text).toLowerCase(Locale.ROOT)).matches();
    }

    static String maskMeetingTimes(String text) {
        var meeting = TIMED_MEETING.matcher(text.replace('’', '\''));
        if (!meeting.find()) {
            return text;
        }
        var masked = new StringBuilder(text);
        // Keep offsets stable and let address recognition start again at the actual street number.
        do {
            int start = meeting.start("time");
            int end = meeting.end("time");
            masked.replace(start, end, " ".repeat(end - start));
        } while (meeting.find());
        return masked.toString();
    }

    private static boolean containsPrivateDetails(String normalized, String cased) {
        if (PRIVATE_DETAILS.matcher(normalized).find() || NAMED_ADDRESS.matcher(cased).find()
                || STANDALONE_ADDRESS.matcher(normalized).matches() || ADDRESS_AFTER_LEAD_IN.matcher(normalized).find()
                || ADDRESS_LATER_IN_TIMED_MEETING.matcher(normalized).find()) {
            return true;
        }
        var disclosures = IDENTITY_DISCLOSURE.matcher(normalized);
        return disclosures.find() && (disclosures.find() || !ATTRIBUTED_IDENTITY.matcher(normalized).matches());
    }

    private String question() {
        var current = Step.values()[step];
        return band == AgeBand.AGES_9_TO_12 ? current.detailed : current.simple;
    }

    private ComicPrivacy.Turn prompt() {
        var kind = Step.values()[step] == Step.PROTAGONIST ? ComicPrivacy.Kind.NAME : null;
        return new ComicPrivacy.Turn("assistant", clarifying ? CLARIFICATION : question(),
                kind == null ? null : ComicPrivacy.Label.FICTION, kind, true);
    }

    private Reply retryIdea() {
        return redirect("Try a short, made-up, friendly idea. Keep private details to yourself. " + question());
    }

    private Reply redirect(String message) {
        // A visible count shows that a repeated withheld message was still handled.
        withheld++;
        return new Reply("Message withheld", withheld > 1 ? "Still withheld (" + withheld + " tries). " + message
                : message, true);
    }
}
