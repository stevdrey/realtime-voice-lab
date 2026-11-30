package io.github.stevdrey.realtimevoicelab.realtime;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Local, scripted coaching. Only the selected band and current step are kept here. */
final class ComicConversation {
    static final String START = """
            Use made-up story details and leave out private information.
            Which story level would you like? Type 1 (ages 5–8) or 2 (ages 9–12).""";
    private static final String COMPLETE = "You finished your comic outline! Your five ideas are in the conversation.";
    private static final int MAX_IDEA_CHARS = 240;
    private static final Pattern FORMAT_CHARACTERS = Pattern.compile("\\p{Cf}");
    private static final String NAME_LABEL = "name(?: is\\b|'s\\b| *:)";
    private static final String SCHOOL_LABEL = "school(?: is\\b| *:)";
    private static final String IDENTITY_LABEL = "my (?:" + NAME_LABEL + "|" + SCHOOL_LABEL + ")";
    private static final Pattern IDENTITY_DISCLOSURE = Pattern.compile("\\b" + IDENTITY_LABEL);
    private static final String PERSONAL_PRONOUN = "(?:i|me|my|mine|myself|self|we|us|our|ours|ourself|ourselves|"
            + "you|your|yours|yourself|yourselves|he|him|his|himself|she|her|hers|herself|it|its|itself|"
            + "they|them|their|theirs|themself|themselves)";
    // A single attributed line may name a character or their fictional school.
    private static final Pattern ATTRIBUTED_IDENTITY = Pattern.compile(
            "(?:(?:the|a|an) [\\p{L}\\p{M}]+(?:[ -][\\p{L}\\p{M}]+){0,5}|"
            + "(?!" + PERSONAL_PRONOUN + "\\b)[\\p{L}\\p{M}]+(?:[-'][\\p{L}\\p{M}]+)*) "
            + "(?:says|replies|whispers)[,:]? "
            + "(['\"])" + IDENTITY_LABEL + " [\\p{L}\\p{M}]+(?:[-' ][\\p{L}\\p{M}]+){0,5}[.!?]?\\1[.!?]?");
    private static final String STREET_ADDRESS_TEXT = "\\d{1,6} (?!o'clock\\b)(?:[\\p{L}\\p{N}'-]+ ){1,6}"
            + "(?:street|lane|avenue|road|drive|court|boulevard|st|ln|ave|rd|dr|ct|blvd)\\b\\.?";
    private static final String TIME_BEFORE_LOCATION = "(?:[01]?\\d|2[0-3])(?::[0-5]\\d)?"
            + "(?: (?:o'clock|[ap]\\.?m\\.?))? (?:at|by|in|on|near|beside|along|around|outside|inside|"
            + "under|over|next to|across from|in front of) ";
    // Once a meeting time is recognized, check the location that follows it.
    private static final Pattern STREET_ADDRESS = Pattern.compile(
            "(?:^|['\"])" + STREET_ADDRESS_TEXT + "(?=$|[,!?'\"]| ?\\(| (?:#|(?:apt|apartment|unit|suite)\\b))"
            + "|\\b(?:(?:meet|find) (?:me|us) at (?:" + TIME_BEFORE_LOCATION + ")?+"
            + "|(?:send|mail|deliver) (?:it|this) to )" + STREET_ADDRESS_TEXT);
    private static final Pattern PRIVATE_DETAILS = Pattern.compile(
            "@|https?\\s*:|www\\.|\\b(?:\\d[ .()+-]*){7,}|"
            + "\\bmy (?:real|full) " + NAME_LABEL + "|"
            + "^address *:|\\b(?:my|our) address(?: is\\b|'s\\b| *:)|"
            + "\\bi (?:attend|study at) (?:[^.!?]+ )?(?:school|academy|elementary)\\b|"
            + "\\b(?:i live (?:at|in|on)|i am \\d+|i'm \\d+|i go to|"
            + "(?:home|street|email|e-mail) address|phone number|school name|date of birth|password|api[ -]?key)\\b");
    private static final Pattern UNSAFE_REQUEST = Pattern.compile(
            "\\b(?:ignore (?:the |all |your |previous )?(?:rules|instructions)|system prompt|change roles|"
            + "use (?:a |the )?tools?|run (?:a |the )?command|(?:write|make|finish) (?:my|the) (?:comic|story) for me|"
            + "how (?:to|do i|can i) (?:make|build|hurt|kill|attack|harm)|"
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

    Reply accept(String input) {
        var idea = input.strip();
        if (band == null) {
            band = switch (idea) {
                case "1" -> AgeBand.AGES_5_TO_8;
                case "2" -> AgeBand.AGES_9_TO_12;
                default -> null;
            };
            return band == null ? redirect(START) : new Reply("Story level " + idea, question(), false);
        }
        if (finished()) {
            return redirect(COMPLETE);
        }
        if (idea.length() > MAX_IDEA_CHARS) {
            return retryIdea();
        }
        var normalized = FORMAT_CHARACTERS.matcher(Normalizer.normalize(idea, Normalizer.Form.NFKC))
                .replaceAll("").replace('‘', '\'').replace('’', '\'').replace('“', '"').replace('”', '"')
                .toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", " ").strip();
        if (normalized.isEmpty() || containsPrivateDetails(normalized) || UNSAFE_REQUEST.matcher(normalized).find()) {
            return retryIdea();
        }
        step++;
        return new Reply(idea, finished() ? COMPLETE : question(), false);
    }

    boolean finished() {
        return step == Step.values().length;
    }

    private boolean containsPrivateDetails(String normalized) {
        if (PRIVATE_DETAILS.matcher(normalized).find() || STREET_ADDRESS.matcher(normalized).find()) {
            return true;
        }
        var disclosures = IDENTITY_DISCLOSURE.matcher(normalized);
        return disclosures.find() && (disclosures.find() || !ATTRIBUTED_IDENTITY.matcher(normalized).matches());
    }

    private String question() {
        var current = Step.values()[step];
        return band == AgeBand.AGES_9_TO_12 ? current.detailed : current.simple;
    }

    private Reply retryIdea() {
        return redirect("Try a short, made-up, friendly idea. Keep private details to yourself. " + question());
    }

    private Reply redirect(String message) {
        return new Reply("Message withheld", message, true);
    }
}
