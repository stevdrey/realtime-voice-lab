package io.github.stevdrey.realtimevoicelab.realtime;

import static io.github.stevdrey.realtimevoicelab.realtime.ComicPrivacyPatterns.*;
import static java.util.stream.Collectors.joining;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Locates private details locally and uses Laya only when ownership needs interpretation. */
final class ComicPrivacy {
    enum Language {
        EN, ES;

        static Language detect(String text) {
            return SPANISH.matcher(text).find() ? ES : EN;
        }
    }

    enum Label { FICTION, PERSONAL, UNCERTAIN }

    enum Kind {
        ADDRESS("an address", "una dirección"), PHONE("a number", "un número"), EMAIL("an email", "un correo"),
        HANDLE("a username", "un usuario"), SCHOOL("a school", "una escuela"), ROUTINE("a place", "un lugar"),
        DATE("a date", "una fecha"), UNIT("a number", "un número"), NAME("a name", "un nombre"),
        LINK("a link", "un enlace"), AGE("an age", "una edad");

        private final String english;
        private final String spanish;

        Kind(String english, String spanish) {
            this.english = english;
            this.spanish = spanish;
        }

        String placeholder(Language language) {
            return "[" + (language == Language.ES ? spanish : english) + "]";
        }
    }

    record Turn(String role, String text, Label referent, Kind kind, boolean startsStage) {
        Turn(String role, String text, Label referent, Kind kind) {
            this(role, text, referent, kind, false);
        }

        Turn(String role, String text) {
            this(role, text, null, null);
        }
    }

    record Input(String text, List<Turn> history, Language language, boolean legacyBlock, boolean locationPrompt) {
        Input {
            history = List.copyOf(history);
        }

        Input(String text, List<Turn> history, Language language, boolean legacyBlock) {
            this(text, history, language, legacyBlock, false);
        }
    }

    enum ReviewStatus { ACCEPTED, WITHHELD, UNAVAILABLE }

    record Result(String text, boolean clarify, ReviewStatus status, Label declared, Language language) {
        static Result unavailable(Language language) {
            return new Result("", false, ReviewStatus.UNAVAILABLE, null, language);
        }

        boolean withheld() {
            return status != ReviewStatus.ACCEPTED;
        }
    }

    record Scores(double fiction, double personal, double uncertain) {
        Scores {
            if (!valid(fiction) || !valid(personal) || !valid(uncertain)
                    || Math.abs(fiction + personal + uncertain - 1) > 0.00001) {
                throw new IllegalArgumentException("Invalid model scores");
            }
        }

        private static boolean valid(double value) {
            return Double.isFinite(value) && value >= 0 && value <= 1;
        }

        Label label() {
            if (personal >= fiction && personal >= uncertain) {
                return Label.PERSONAL;
            }
            return fiction > uncertain ? Label.FICTION : Label.UNCERTAIN;
        }

        double fictionMargin() {
            return fiction - Math.max(personal, uncertain);
        }
    }

    @FunctionalInterface
    interface Judge {
        Scores decide(Input input, String detail) throws Exception;
    }

    private static final Pattern SPANISH = Pattern.compile(
            "(?iu)[¿¡ñáéíóú]|\\b(?:el|la|los|las|un|una|mi|yo|me llamo|en|es|vivo|calle|escuela|arroba|punto|número)\\b");
    private static final Pattern GRAPHEME = Pattern.compile("\\X");
    private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^[ ,.!?;:\\t]+|[ ,.!?;:\\t]+$");
    private static final Pattern URL = Pattern.compile("(?iu)(?:https?\\s*://|www\\.)[^\\s<>\"]+");
    private static final Pattern AGE = Pattern.compile(
            "(?iu)(?:(?:i am|i['’]m)\\s+|(?:yo\\s+)?tengo\\s+)(?<detail>\\d{1,3}(?:\\s+(?:years? old|años))?)"
            + "(?=\\s*(?:$|[.,!?:;]|and\\b|y\\b))");
    private static final Pattern PRIVATE_CREDENTIAL = Pattern.compile(
            "(?iu)\\b(?:password|api[ -]?key|contraseña|clave)\\b(?:\\s+(?:is|es))?(?:\\s*[:=]\\s*|\\s+)\\S");
    private static final Pattern FICTIONAL_CONTACT_LABEL = Pattern.compile(
            "(?iu)\\b(?:(?:fictional|made[- ]up|invented|imaginary)\\h+"
            + "(?:address|phone(?: number)?|email|handle)|(?:dirección|teléfono|correo|usuario)\\h+"
            + "(?:fictici[oa]|inventad[oa]))\\h*(?:(?:is|es)\\b|:)?\\h*$");
    private static final String COLON_NAME_LABEL = "\\b(?:my (?:real |full )?name(?: is)?|mi nombre(?: real)?(?: es)?)\\s*:";
    private static final Pattern COLON_NAME_OWNER = Pattern.compile("(?iu)" + COLON_NAME_LABEL + "\\s*$");
    private static final Pattern COLON_NAME = Pattern.compile("(?iu)" + COLON_NAME_LABEL
            + "\\s*(?<detail>[^.!?;,:«»“”\"]+?)(?=\\s+(?:and|but|y|pero)\\b|[.!?;,:«»“”\"]|$)");
    private static final Pattern ADDRESS_UNIT_SUFFIX = Pattern.compile(
            "(?iu)\\.?,?\\s*(?:\\(\\s*)?(?:(?:apt\\.?|apartment|suite|unit|depto\\.?|apartamento)\\s+|#\\s*)"
            + "(?<unit>[\\p{L}\\p{N}]+(?:-[\\p{L}\\p{N}]+)*)(?:\\s*\\))?");
    private static final Pattern STREET_ABBREVIATION = Pattern.compile("\\b(?:st|ln|ave|rd|dr|ct|blvd)\\.?$");
    private static final List<String> EN_SMALL_NUMBERS = List.of("zero", "one", "two", "three", "four", "five", "six",
            "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
            "seventeen", "eighteen", "nineteen");
    private static final List<String> EN_TENS = List.of("twenty", "thirty", "forty", "fifty", "sixty", "seventy",
            "eighty", "ninety");
    private static final Pattern PHONE_DIGIT = Pattern.compile(
            "(?U)(?:(?<repeat>double|doble)\\h+)?(?<value>\\d|\\p{L}+)");
    private static final String DISCLOSURE_LEAD_IN = "(?:" + PERSONAL_MARKER.pattern()
            + "|" + ALIAS_OWNER.pattern() + "|" + SCHOOL_OWNER.pattern() + "|" + ROUTINE_OWNER.pattern()
            + "|" + COLON_NAME_LABEL + "|" + FICTIONAL_CONTACT_LABEL.pattern() + ")\\s*:?\\s*";
    private static final Pattern TRAILING_DISCLOSURE = Pattern.compile(DISCLOSURE_LEAD_IN + "$", PERSONAL_MARKER.flags());
    private static final Pattern REDACTED_DISCLOSURE = Pattern.compile(DISCLOSURE_LEAD_IN
            + Arrays.stream(Kind.values()).flatMap(kind -> Arrays.stream(Language.values()).map(kind::placeholder))
                    .distinct().map(Pattern::quote).collect(joining("|", "(?:", ")"))
            + "(?=$|[.!?,;:'\"»)]| +(?:and|or|but|y|o|pero)\\b)", PERSONAL_MARKER.flags());
    private static final Pattern NARRATIVE_ENCOUNTER = Pattern.compile(
            "(?iu)(?:^|[.!?;])\\s*(?:a|an|the|un|una|el|la) "
            + "(?:[\\p{L}\\p{M}'-]+ ){1,5}(?:meets|greets|finds|follows|encuentra a|saluda a|sigue a) $");
    private static final Pattern DISCLOSURE_CONNECTORS = Pattern.compile(
            "(?iu)\\b(?:and|or|y|o)\\b|[\\s\\p{P}|=+&]+");
    private static final String SPEAKER_WORD = "[\\p{L}\\p{M}]+(?:[-'’][\\p{L}\\p{M}]+)*";
    private static final Pattern SPEAKER_ONLY = Pattern.compile(
            "(?iu)(?:(?:and|y)\\s+)?(?:(?:then|luego|después)\\s+)?(?:(?:the|a|an|el|la|un|una|my|mi)\\s+"
            + "(?:(?!(?:the|a|an|el|la|un|una|and|y|then|luego)\\b)" + SPEAKER_WORD + "\\s+){0,5})?" + SPEAKER_WORD);
    private static final Pattern MEETING_LEAD_IN = Pattern.compile("(?iu)(?:meet (?:me |us )?|find (?:me|us) )at");
    private static final Pattern IMPLICIT_SCOPE = Pattern.compile("(?iu)^[\\s,.!?¿¡]*(?:no[,.! ]+)?"
            + "(?:(?:ahora (?:quiero |voy a )?)?(?:estoy |quiero |voy a )?(?:habl(?:o|ar)(?: de| sobre) mí|"
            + "(?:digo|decir) dónde (?:vivo|estudio) yo)|(?:i (?:mean|want to talk)|i['’]m talking)"
            + "(?: about)? (?:myself|my (?:real|actual|own) (?:name|school|address)|where i (?:actually|really) live))"
            + "(?: ahora| now| this time)?[\\s,.!?]*$");
    private static final int MAX_LOCATED_DETAILS = 12;
    private static final double FICTION_MARGIN = 0.10;
    private final Judge judge;

    ComicPrivacy(Judge judge) {
        this.judge = judge;
    }

    static String withoutRedactedDisclosures(String text) {
        // Match only a known redaction in place of a disclosure value. The surrounding story is still reviewed.
        return REDACTED_DISCLOSURE.matcher(text).replaceAll("; ");
    }

    Result review(Input input) throws Exception {
        return review(input, null);
    }

    Result review(Input input, Storyboard.Kind projectItem) throws Exception {
        var normalized = normalize(input.text());
        var text = normalized.text();
        var scope = priorScope(input.history());
        var candidates = candidates(text, scope);
        if (IMPLICIT_SCOPE.matcher(text).matches() && candidates.isEmpty()) {
            return new Result("", true, ReviewStatus.WITHHELD, Label.PERSONAL, input.language());
        }
        if (candidates.size() > MAX_LOCATED_DETAILS || PRIVATE_CREDENTIAL.matcher(text).find()
                || ComicConversation.isPronounIdentity(text)
                || input.legacyBlock() && ComicConversation.containsPrivateDetails(removeDisclosures(text, candidates))) {
            return new Result("", false, ReviewStatus.WITHHELD, null, input.language());
        }
        if (candidates.isEmpty() && scope.label() == Label.PERSONAL && !explicitFictionalReplacement(text)) {
            return new Result("", true, ReviewStatus.WITHHELD, null, input.language());
        }
        var redactions = new ArrayList<Detail>();
        var protectedContacts = new HashSet<ContactKey>();
        boolean uncertain = false;
        boolean fictionalQuestion = supportsFictionalReply(input.history(), scope);
        for (var candidate : candidates) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException();
            }
            var label = attribute(text, candidate, candidates, input.history(), scope);
            if (label == null && projectItem != null && !input.legacyBlock()
                    && isFictionalProjectName(text, candidate, projectItem)) {
                label = Label.FICTION;
            }
            if (label == null) {
                var scores = judge.decide(new Input(text, input.history(), input.language(), input.legacyBlock(),
                                input.locationPrompt()),
                        text.substring(candidate.start(), candidate.end()));
                label = scores.label();
                boolean supportedShortFiction = fictionalQuestion && shortAnswer(text, candidate)
                        && !input.locationPrompt();
                if (label == Label.FICTION
                        && !supportedShortFiction
                        && !(candidate.kind() == Kind.NAME && !input.legacyBlock() && scores.fictionMargin() >= FICTION_MARGIN
                        && !shortAnswer(text, candidate))) {
                    label = Label.UNCERTAIN;
                }
            }
            if (label != Label.FICTION) {
                redactions.add(candidate);
                uncertain |= label == Label.UNCERTAIN;
                var key = contactKey(text, candidate);
                if (key != null) {
                    protectedContacts.add(key);
                }
            }
        }
        if (redactions.isEmpty()) {
            return new Result(input.text(), false, ReviewStatus.ACCEPTED, null, input.language());
        }
        var protectedDetails = candidates.stream()
                .filter(detail -> redactions.contains(detail) || protectedContacts.contains(contactKey(text, detail)))
                .toList();
        var remaining = removeDisclosures(text, protectedDetails);
        if (onlyDisclosureConnectors(remaining) || onlyDisclosureInQuotes(remaining)) {
            return new Result("", uncertain, ReviewStatus.WITHHELD, null, input.language());
        }
        var originalRanges = protectedDetails.stream().map(normalized::originalRange).toList();
        return new Result(remove(input.text(), originalRanges, input.language()), false, ReviewStatus.ACCEPTED,
                null, input.language());
    }

    private boolean isFictionalProjectName(String text, Detail candidate, Storyboard.Kind kind) {
        if (candidate.kind() != Kind.NAME || REAL_OWNER.matcher(text).find()) {
            return false;
        }
        var prefix = text.substring(0, candidate.start());
        return switch (kind) {
            case CHARACTER -> false; // Character labels already have their own fictional prompt.
            case SCENE -> stripPunctuation(prefix).isEmpty() && stripPunctuation(text.substring(candidate.end())).isEmpty();
            case PANEL, DIALOGUE -> NARRATIVE_ENCOUNTER.matcher(prefix).find();
        };
    }

    private List<Detail> candidates(String text, Scope scope) {
        var extra = new ArrayList<Detail>();
        var explicitEmails = spans(text, EXPLICIT_SPOKEN_EMAIL, Kind.EMAIL);
        extra.addAll(explicitEmails);
        spans(text, BARE_SPOKEN_EMAIL, Kind.EMAIL).stream()
                .filter(span -> explicitEmails.stream().noneMatch(span::overlaps)).forEach(extra::add);
        extra.addAll(spans(text, SPOKEN_PHONE, Kind.PHONE));
        extra.addAll(spans(text, COMPACT_PHONE, Kind.PHONE));
        var addressText = scope.label() == Label.PERSONAL ? text : maskLeadingDriveAction(ComicConversation.maskMeetingTimes(text));
        spans(addressText, EN_ADDRESS, Kind.ADDRESS).stream()
                .filter(span -> !PROSE_DIRECTION.matcher(text.substring(span.start(), span.end())).find())
                .forEach(extra::add);
        extra.addAll(spans(text, ES_ADDRESS, Kind.ADDRESS));
        extra.addAll(spans(text, ES_NUMBER_FIRST, Kind.ADDRESS));
        extra.addAll(spans(text, URL, Kind.LINK));
        extra.addAll(spans(text, AGE, Kind.AGE));
        extra.addAll(spans(text, COLON_NAME, Kind.NAME));
        extra.addAll(spans(text, FIRST_PERSON_NAME, Kind.NAME));
        var routines = spans(text, PRECISE_ROUTINE_EN, Kind.ROUTINE);
        var owners = ALIAS_OWNER.matcher(text);
        while (owners.find()) {
            var value = ALIAS_VALUE.matcher(text).region(owners.end(), text.length());
            if (value.lookingAt() && value.group("detail").split("\\s+").length <= 6) {
                extra.add(new Detail(value.start("detail"), value.end("detail"), Kind.NAME));
            }
        }

        var originals = new ArrayList<Detail>();
        for (var pattern : ORIGINAL_SPANS) {
            for (var span : spans(addressText, pattern, Kind.NAME)) {
                if (originals.stream().noneMatch(span::overlaps)) {
                    originals.add(new Detail(span.start(), span.end(), kindOf(text.substring(span.start(), span.end()))));
                }
            }
        }
        originals.removeIf(span -> span.kind() == Kind.ROUTINE && routines.stream().anyMatch(span::overlaps));
        extra.addAll(routines);
        extra.addAll(originals);
        extra.replaceAll(span -> includeAddressUnit(text, span));
        expandShortReply(text, scope, extra);
        extra.sort(Comparator.comparingInt(Detail::length).reversed());
        var selected = new ArrayList<Detail>();
        for (var span : extra) {
            if (selected.stream().noneMatch(span::overlaps)) {
                selected.add(span);
            }
        }
        selected.sort(Comparator.comparingInt(Detail::start));
        return selected;
    }

    private Detail includeAddressUnit(String text, Detail span) {
        if (span.kind() != Kind.ADDRESS) {
            return span;
        }
        var suffix = ADDRESS_UNIT_SUFFIX.matcher(text).region(span.end(), text.length());
        return suffix.lookingAt() ? new Detail(span.start(), suffix.end(), Kind.ADDRESS) : span;
    }

    private void expandShortReply(String text, Scope scope, ArrayList<Detail> candidates) {
        if (scope.label() == Label.PERSONAL) {
            var location = LOCATION_ANSWER.matcher(text);
            if (location.matches() && location.group(1).split("\\s+").length <= 12
                    && candidates.stream().anyMatch(span -> span.kind() == Kind.ADDRESS
                            && span.end() == location.end(1) && span.start() >= location.start(1))) {
                candidates.add(new Detail(location.start(1), location.end(1), Kind.ADDRESS));
            }
        }
        if ((scope.label() == Label.PERSONAL || scope.label() == Label.UNCERTAIN) && scope.kind() == Kind.EMAIL) {
            var mail = TYPED_EMAIL_ANSWER.matcher(text);
            if (mail.matches() && mail.group(1).split("\\s+").length <= 14
                    && candidates.stream().anyMatch(span -> span.kind() == Kind.EMAIL
                            && span.end() == mail.end(1) && span.start() > mail.start(1)
                            && SPOKEN_MAIL_PART.matcher(text.substring(mail.start(1), span.start())).find())) {
                candidates.add(new Detail(mail.start(1), mail.end(1), Kind.EMAIL));
            }
        }
    }

    private List<Detail> spans(String text, Pattern pattern, Kind kind) {
        var spans = new ArrayList<Detail>();
        var matcher = pattern.matcher(text);
        boolean detailGroup = matcher.namedGroups().containsKey("detail");
        while (matcher.find()) {
            spans.add(new Detail(detailGroup ? matcher.start("detail") : matcher.start(),
                    detailGroup ? matcher.end("detail") : matcher.end(), kind));
        }
        return spans;
    }

    private Kind kindOf(String value) {
        if (value.contains("@")) {
            return value.startsWith("@") ? Kind.HANDLE : Kind.EMAIL;
        }
        if (KIND_PHONE.matcher(value).find()) {
            return Kind.PHONE;
        }
        if (KIND_ROUTINE.matcher(value).find()) {
            return Kind.ROUTINE;
        }
        if (KIND_SCHOOL.matcher(value).find()) {
            return Kind.SCHOOL;
        }
        if (KIND_DATE.matcher(value).find()) {
            return Kind.DATE;
        }
        if (KIND_ADDRESS.matcher(value).find()) {
            return Kind.ADDRESS;
        }
        if (KIND_UNIT.matcher(value).find()) {
            return Kind.UNIT;
        }
        return Kind.NAME;
    }

    private Scope priorScope(List<Turn> history) {
        for (int i = history.size() - 1; i >= Math.max(0, history.size() - 4); i--) {
            var turn = history.get(i);
            if (turn.role().equals("user")) {
                boolean personal = CHILD_PERSONAL.matcher(turn.text()).find() || turn.referent() == Label.PERSONAL;
                boolean fiction = CHILD_FICTION.matcher(turn.text()).find() || turn.referent() == Label.FICTION;
                if (personal || fiction) {
                    return new Scope(personal && fiction ? Label.UNCERTAIN : personal ? Label.PERSONAL : Label.FICTION,
                            null, true);
                }
            } else if (turn.role().equals("assistant") && (turn.referent() != null || turn.startsStage())) {
                // Earlier stages still inform the model but cannot decide ownership for the current question.
                return new Scope(turn.referent(), turn.kind(), false);
            }
        }
        return new Scope(null, null, false);
    }

    private Label attribute(String text, Detail candidate, List<Detail> candidates, List<Turn> history, Scope scope) {
        if (candidate.kind() == Kind.LINK || candidate.kind() == Kind.AGE
                || candidate.kind() == Kind.ADDRESS && sharesAddressWithSpeaker(text, candidate, candidates)) {
            return Label.PERSONAL;
        }
        var quote = QUOTES.matcher(text);
        int anchor = candidate.start();
        int quoteEnd = anchor;
        while (quote.find()) {
            if (quote.start() <= candidate.start() && candidate.end() <= quote.end()) {
                anchor = quote.start();
                quoteEnd = quote.end();
                break;
            }
        }
        boolean quoted = anchor != candidate.start();
        var boundaries = CLAUSE_BREAK.matcher(text.substring(0, anchor));
        int lower = 0;
        while (boundaries.find()) {
            if (!quoted || !boundaries.group().equals(",")) {
                lower = boundaries.end();
            }
        }
        String prefix = text.substring(lower, anchor);
        int personal = lastMatch(PERSONAL_MARKER.matcher(prefix));
        int fictional = lastMatch(FICTION_MARKER.matcher(prefix));
        if (quoted) {
            boolean character = personal < 0 && (SPEAKS.matcher(prefix).find() && fictional >= 0
                    || QUOTE_SPEAKER.matcher(prefix).find());
            return switch (candidate.kind()) {
                case ADDRESS, PHONE, EMAIL, HANDLE, UNIT, ROUTINE -> character
                        && explicitlyFictionalContact(text.substring(anchor + 1, candidate.start()))
                        ? Label.FICTION : Label.UNCERTAIN;
                case NAME, SCHOOL -> quotedIdentity(text.substring(lower, quoteEnd), character);
                default -> character ? Label.FICTION : null;
            };
        }
        if (SCHOOL_OWNER.matcher(prefix).find() || ROUTINE_OWNER.matcher(prefix).find()
                || ALIAS_OWNER.matcher(prefix).find() || COLON_NAME_OWNER.matcher(prefix).find()) {
            return Label.PERSONAL;
        }
        if (personal > fictional) {
            return scope.child() && scope.label() == Label.FICTION && !REAL_OWNER.matcher(prefix).find()
                    ? Label.FICTION : Label.PERSONAL;
        }
        if (personal < 0 && FICTIONAL_OWNER.matcher(prefix).find() || STORY_SUBJECT.matcher(prefix).find()
                || STORY_OWNER.matcher(prefix).find() && STORY_DETAIL.matcher(prefix).find()) {
            return Label.FICTION;
        }
        if (shortAnswer(text, candidate)) {
            if (!history.isEmpty() && scope.label() == null) {
                var last = history.getLast();
                if (last.role().equals("assistant") && PERSONAL_QUESTION.matcher(last.text()).find()) {
                    return Label.PERSONAL;
                }
            }
            if (scope.kind() == candidate.kind() || scope.kind() == null
                    && (scope.child() || scope.label() != Label.FICTION)) {
                return scope.label();
            }
        }
        return null;
    }

    private boolean explicitlyFictionalContact(String quotePrefix) {
        return FICTIONAL_CONTACT_LABEL.matcher(quotePrefix).find() && !REAL_OWNER.matcher(quotePrefix).find();
    }

    private Label quotedIdentity(String attribution, boolean character) {
        if (ComicConversation.isPronounIdentity(attribution)) {
            return Label.PERSONAL;
        }
        return character || ComicConversation.isAttributedIdentity(attribution) ? Label.FICTION : null;
    }

    private boolean sharesAddressWithSpeaker(String text, Detail address, List<Detail> candidates) {
        var attribution = SHARED_ADDRESS_SUFFIX.matcher(text).region(address.end(), text.length());
        if (!attribution.lookingAt()) {
            return false;
        }
        var leadIn = OTHER_ADDRESS_LEAD_IN.matcher(text).region(attribution.end(), text.length());
        if (!leadIn.lookingAt()) {
            return true;
        }
        String key = addressKey(text.substring(address.start(), address.end()));
        int nextStart = leadIn.end();
        return candidates.stream().noneMatch(candidate -> candidate.kind() == Kind.ADDRESS && candidate.start() == nextStart
                && !addressKey(text.substring(candidate.start(), candidate.end())).equals(key));
    }

    private ContactKey contactKey(String text, Detail detail) {
        return switch (detail.kind()) {
            case ADDRESS -> new ContactKey(Kind.ADDRESS, addressKey(text.substring(detail.start(), detail.end())));
            case PHONE -> new ContactKey(Kind.PHONE, phoneKey(text.substring(detail.start(), detail.end())));
            default -> null;
        };
    }

    private String addressKey(String address) {
        var value = address.toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", " ");
        var apartment = ADDRESS_UNIT_SUFFIX.matcher(value);
        String unit = apartment.find() && apartment.end() == value.length() ? " #" + apartment.group("unit") : "";
        var street = normalizeHouseNumber(unit.isEmpty() ? value : value.substring(0, apartment.start()));
        var suffix = STREET_ABBREVIATION.matcher(street);
        if (!suffix.find()) {
            return street + unit;
        }
        var expanded = switch (suffix.group().replace(".", "")) {
            case "st" -> "street";
            case "ln" -> "lane";
            case "ave" -> "avenue";
            case "rd" -> "road";
            case "dr" -> "drive";
            case "ct" -> "court";
            case "blvd" -> "boulevard";
            default -> throw new IllegalStateException("Unrecognized street abbreviation");
        };
        return street.substring(0, suffix.start()) + expanded + unit;
    }

    private String normalizeHouseNumber(String street) {
        var english = EN_ADDRESS.matcher(street);
        if (english.matches() && Character.isLetter(street.codePointAt(english.start("number")))) {
            var written = english.group("number");
            return englishHouseNumber(written) + street.substring(english.end("number"));
        }
        var spanish = ES_ADDRESS.matcher(street);
        if (spanish.matches() && spanish.group("numberMarker") != null) {
            return street.substring(0, spanish.start("numberMarker")) + street.substring(spanish.end("numberMarker"));
        }
        return street;
    }

    private String englishHouseNumber(String words) {
        int thousands = 0;
        int group = 0;
        for (var word : words.split("[ -]+")) {
            switch (word) {
                case "and" -> {
                    if (thousands + group == 0 || group % 100 != 0) {
                        return words;
                    }
                }
                case "thousand" -> {
                    if (thousands != 0 || group == 0 || group > 99) {
                        return words;
                    }
                    thousands = group * 1000;
                    group = 0;
                }
                case "hundred" -> {
                    if (group < 1 || group > 9) {
                        return words;
                    }
                    group *= 100;
                }
                default -> {
                    int tens = EN_TENS.indexOf(word);
                    int value = tens < 0 ? EN_SMALL_NUMBERS.indexOf(word) : (tens + 2) * 10;
                    int remainder = group % 100;
                    if (value < 0 || remainder != 0 && !(remainder >= 20 && remainder % 10 == 0
                            && value >= 1 && value <= 9)) {
                        return words;
                    }
                    group += value;
                }
            }
        }
        return Integer.toString(thousands + group);
    }

    private String phoneKey(String phone) {
        var digits = new StringBuilder();
        var token = PHONE_DIGIT.matcher(phone.toLowerCase(Locale.ROOT));
        while (token.find()) {
            var value = token.group("value");
            int digit = switch (value) {
                case "zero", "oh", "cero" -> 0;
                case "one", "uno", "una" -> 1;
                case "two", "dos" -> 2;
                case "three", "tres" -> 3;
                case "four", "cuatro" -> 4;
                case "five", "cinco" -> 5;
                case "six", "seis" -> 6;
                case "seven", "siete" -> 7;
                case "eight", "ocho" -> 8;
                case "nine", "nueve" -> 9;
                default -> Character.digit(value.codePointAt(0), 10);
            };
            if (digit < 0) {
                return phone;
            }
            digits.append(digit);
            if (token.group("repeat") != null) {
                digits.append(digit);
            }
        }
        // An explicit +1 country code and the ten-digit national form identify the same NANP number.
        if (phone.startsWith("+") && digits.length() == 11 && digits.charAt(0) == '1'
                && digits.charAt(1) >= '2' && digits.charAt(4) >= '2') {
            return digits.substring(1);
        }
        return digits.toString();
    }

    private int lastMatch(Matcher matches) {
        int last = -1;
        while (matches.find()) {
            last = matches.start();
        }
        return last;
    }

    private boolean supportsFictionalReply(List<Turn> turns, Scope scope) {
        if (scope.label() != null || turns.isEmpty()) {
            return false;
        }
        var last = turns.getLast();
        return last.role().equals("assistant") && NARRATIVE_QUESTION.matcher(last.text()).find()
                && !OWNERSHIP_CHOICE.matcher(last.text()).find();
    }

    private boolean explicitFictionalReplacement(String text) {
        return FICTIONAL_REPLACEMENT.matcher(text).find() && !PERSONAL_MARKER.matcher(text).find()
                && !CHILD_PERSONAL.matcher(text).find() && !SHARED_ADDRESS_SUFFIX.matcher(text).find();
    }

    private boolean shortAnswer(String text, Detail candidate) {
        return SHORT_PREFIX.matcher(stripPunctuation(text.substring(0, candidate.start()))).matches()
                && stripPunctuation(text.substring(candidate.end())).isEmpty();
    }

    private String stripPunctuation(String text) {
        return EDGE_PUNCTUATION.matcher(text).replaceAll("");
    }

    private boolean onlyDisclosureConnectors(String text) {
        var remainder = stripPunctuation(text);
        return SHORT_PREFIX.matcher(remainder).matches() || MEETING_LEAD_IN.matcher(remainder).matches()
                || DISCLOSURE_CONNECTORS.matcher(text).replaceAll("").isEmpty();
    }

    private boolean onlyDisclosureInQuotes(String text) {
        var quote = QUOTES.matcher(text);
        int cursor = 0;
        while (quote.find()) {
            var attribution = SPEAKS.matcher(stripPunctuation(text.substring(cursor, quote.start())));
            var dialogue = text.substring(quote.start() + 1, quote.end() - 1);
            if (!attribution.find() || !SPEAKER_ONLY.matcher(attribution.replaceFirst("").strip()).matches()
                    || !onlyDisclosureConnectors(dialogue)) {
                return false;
            }
            cursor = quote.end();
        }
        if (cursor == 0) {
            return false;
        }
        var tail = text.substring(cursor);
        var sharedAddress = SHARED_ADDRESS_SUFFIX.matcher(tail);
        return onlyDisclosureConnectors(tail)
                || sharedAddress.lookingAt() && stripPunctuation(tail.substring(sharedAddress.end())).isEmpty();
    }

    private String removeDisclosures(String text, List<Detail> details) {
        var remaining = new StringBuilder();
        int cursor = 0;
        for (var span : details) {
            var prefix = text.substring(cursor, span.start());
            // Scrub the lead-in only for privacy and story-progress checks, preserving it in the visible reply.
            remaining.append(TRAILING_DISCLOSURE.matcher(prefix).replaceFirst("")).append("; ");
            cursor = span.end();
        }
        return remaining.append(text, cursor, text.length()).toString();
    }

    private String remove(String text, List<Detail> details, Language language) {
        var result = new StringBuilder();
        int cursor = 0;
        for (var span : details) {
            result.append(text, cursor, Math.max(cursor, span.start()));
            result.append(span.kind().placeholder(language));
            cursor = Math.max(cursor, span.end());
        }
        return result.append(text, cursor, text.length()).toString();
    }

    private Normalized normalize(String original) {
        var starts = new ArrayList<Integer>();
        var ends = new ArrayList<Integer>();
        var text = new StringBuilder();
        var clusters = GRAPHEME.matcher(original);
        while (clusters.find()) {
            var cluster = FORMAT.matcher(Normalizer.normalize(clusters.group(), Normalizer.Form.NFKC)).replaceAll("");
            text.append(cluster);
            for (int i = 0; i < cluster.length(); i++) {
                starts.add(clusters.start());
                ends.add(clusters.end());
            }
        }
        return new Normalized(text.toString(), starts, ends);
    }

    private record Detail(int start, int end, Kind kind) {
        boolean overlaps(Detail other) {
            return start < other.end && other.start < end;
        }

        int length() {
            return end - start;
        }
    }

    private record Scope(Label label, Kind kind, boolean child) {}

    private record ContactKey(Kind kind, String value) {}

    private record Normalized(String text, List<Integer> starts, List<Integer> ends) {
        Detail originalRange(Detail normalized) {
            return new Detail(starts.get(normalized.start()), ends.get(normalized.end() - 1), normalized.kind());
        }
    }
}
