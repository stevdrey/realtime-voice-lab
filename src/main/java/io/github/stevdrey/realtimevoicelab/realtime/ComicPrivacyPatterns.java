package io.github.stevdrey.realtimevoicelab.realtime;

import java.util.List;
import java.util.regex.Pattern;

/** Bilingual transcript patterns for locating details and attributing them to speakers. */
final class ComicPrivacyPatterns {
    private static final int IGNORE_CASE = Pattern.CASE_INSENSITIVE;
    private ComicPrivacyPatterns() {}

    static final Pattern PERSONAL_MARKER = pattern("\\b(?:my (?:actual |real |full )?(?:name|surname|last name|address|school|e-?mail|phone(?: number"
            + ")?|number|username|birthday|date of birth|apartment)\\s*(?:is\\b|['’]s\\b|:)|i (?:actually |really "
            + ")?(?:live (?:at|in|on)\\b|go to\\b|study at\\b|attend\\b|was born\\b)|(?:call|text|email|e-mail|conta"
            + "ct) me(?: at| on)\\b|mi (?:verdadero |real )?(?:nombre|apellido|dirección|domicilio|escuela|coleg"
            + "io|correo(?: electrónico)?|teléfono|número|usuario|cumpleaños|fecha de nacimiento|apartamento)(?"
            + ": (?:real|verdadero|verdadera|completo|completa))?\\s*(?:es\\b|se llama\\b|:)|(?:(?:yo )?vivo (?:en"
            + "|cerca de)\\b|estudio en\\b|nací\\b|me llamo\\b|escr[ií]beme\\b|ll[aá]mame\\b)|i(?:['’]m| am) called\\b"
            + "|(?:and i|y yo) (?:at|on|in|en)\\b)", IGNORE_CASE);
    static final Pattern FICTION_MARKER = pattern("\\b(?:my character(?:'s|’s)?|the (?:dragon|wizard|heroine|hero|protagonist|character)\\b|in (?:the"
            + "|my|our) (?:comic|story)\\b|mi personaje\\b|(?:el|la) (?:dragón|mago|maga|heroína|héroe|protagonis"
            + "ta|personaje)\\b|en (?:el|mi|nuestro) (?:cómic|cuento)\\b|en (?:la|mi|nuestra) historia\\b)", IGNORE_CASE);
    static final Pattern QUOTES = pattern("«[^»]*»|“[^”]*”|\\\"[^\\\"]*\\\"|(?<!\\w)['‘][^'’\\n]*['’](?!\\w)");
    static final Pattern FICTIONAL_OWNER = pattern("(?:\\bmy character['’]s\\b|\\bde (?:mi|tu|el|la) (?:personaje|dragón|héroe|heroína)\\b)", IGNORE_CASE);
    static final Pattern CLAUSE_BREAK = pattern("[!?;\\n]|\\.(?=\\s|$)|,|\\b(?:but|pero|aunque)\\b|(?=\\b(?:and i|y yo)\\b)", IGNORE_CASE);
    static final Pattern SPEAKS = pattern(
            "\\b(?:says?|replies|reply|whispers?|dice|digo|responde|respondo|susurra|susurro)\\s*[, :]*$", IGNORE_CASE);
    static final Pattern PERSONAL_QUESTION = pattern("^(?:(?:what (?:is|was)|what['’]s) your (?:real |actual |own |home )?(?:name|last name|surname|ad"
            + "dress|school|apartment(?: number)?|e-?mail|phone(?: number)?|username|birthday|date of birth)\\s*"
            + "\\?|which (?:school|class) do you (?:attend|go to|study at)\\s*\\?|¿(?:cuál es tu (?:nombre|apellid"
            + "o|dirección|apartamento|correo|teléfono|usuario|fecha de nacimiento)|cómo se llama tu (?:madre|p"
            + "adre|mamá|papá|escuela|colegio)|en qué (?:dirección vives|escuela estudias|apartamento vives))\\s"
            + "*\\?)$", IGNORE_CASE);
    static final Pattern SHORT_ANSWER_PREFIX = pattern("(?:at|on|in|en|el|es|the|it is|it['’]s|se llama|her name is|his name is)?", IGNORE_CASE);

    static final Pattern ROUTINE_OWNER = pattern("\\b(?:me (?:esperan|recogen|recoge) (?:en|a)\\b|(?:they wait for me|i (?:am|['’]m) picked up) (?:a"
            + "t|by)\\b)", IGNORE_CASE);
    static final Pattern SCHOOL_OWNER = pattern("\\b(?:mi (?:escuela|colegio) de verdad (?:es|se llama)\\b|(?:my (?:actual|real) school) (?:is|['’]"
            + "s)\\b)", IGNORE_CASE);
    static final Pattern REAL_OWNER = pattern("\\b(?:real|actually|actual|in real life|en la vida real|de verdad|verdader[oa])\\b", IGNORE_CASE);
    private static final String SPEAKER_HOME_EN = "where\\h+(?:my\\h+(?:family|parents)\\h+and\\h+)?i\\h+"
            + "(?:(?:also|actually|really)\\h+)?live";
    private static final String SPEAKER_HOME_ES = "donde\\h+(?:(?:también|yo)\\h+){0,2}vivo";
    static final Pattern SHARED_ADDRESS_SUFFIX = pattern("\\s*[.,;!?]?\\s*(?:['’\"”»]\\s*[.,;!?]?\\s*)?(?:"
            + SPEAKER_HOME_EN + "|(?:which is|that['’]s|that is)\\h+(?:also\\h+)?(?:" + SPEAKER_HOME_EN
            + "|my\\h+(?:(?:own|real|actual|home)\\h+)?(?:address|home))"
            + "|and i\\h+(?:also\\h+)?live there"
            + "|" + SPEAKER_HOME_ES + "|(?:que\\h+(?:también\\h+)?es|esa es)\\h+(?:también\\h+)?(?:"
            + SPEAKER_HOME_ES + "|mi\\h+(?:(?:propia|verdadera)\\h+)?(?:dirección|casa))"
            + "|y\\h+(?:yo\\h+)?también vivo\\h+(?:ahí|allí))\\b", IGNORE_CASE);
    static final Pattern OTHER_ADDRESS_LEAD_IN = pattern("\\h+(?:"
            + "(?:(?:right|just)\\h+)?(?:across the (?:street|road)|on the other side of the (?:street|road))\\h*,?\\h+at"
            + "|(?:(?:yo|justo)\\h+){0,2}(?:al otro lado de la calle|enfrente)\\h*,?\\h+en)\\h+", IGNORE_CASE);
    private static final String STORY_SUBJECT_PREFIX = "\\b(?:(?:the|my) (?:dragon|wizard|witch|ghost|heroine|hero|character|protagonist|goblins|moon fol"
            + "k)|(?:el|la|mi) (?:dragón|mago|maga|bruja|fantasma|héroe|heroína|personaje|protagonista|capitana"
            + "))\\s+(?:(?:lives|studies|waits|vives?|estudia|espera)\\s+(?:at|in|on|en)|(?:goes to|attends?|asis"
            + "te a|va a|entra a)(?:\\s+(?:the|el|la))?|(?:uses|usa|se llama|is named|is called)|(?:was born|nac"
            + "ió)(?:\\s+(?:on|el))?)";
    static final Pattern STORY_SUBJECT = pattern(STORY_SUBJECT_PREFIX + "\\s*$", IGNORE_CASE);
    private static final String STORY_OWNER_PREFIX = "(?:(?:for|in) (?:the|my) (?:comic|story)"
            + "|en (?:el|mi) (?:cómic|cuento)|en (?:la|mi) historia)\\b";
    static final Pattern FICTIONAL_REPLACEMENT = pattern("^\\s*(?:" + STORY_OWNER_PREFIX + "(?:\\h*[,;:]\\h*|\\h+))?"
            + STORY_SUBJECT_PREFIX + "\\s+\\p{L}", IGNORE_CASE);
    static final Pattern STORY_OWNER = pattern("\\b" + STORY_OWNER_PREFIX, IGNORE_CASE);
    static final Pattern STORY_DETAIL = pattern("\\b(?:appears?|reads?|shows?|aparece|se lee|figura)\\s*$", IGNORE_CASE);
    static final Pattern NARRATIVE_QUESTION = pattern("\\b(?:fictional|make up|in (?:the|your) (?:comic|story)|(?:your|the) characters?|inventa|inventad"
            + "[oa]|del (?:cuento|cómic|zorro|personaje)|(?:el|la|tus) personajes?|la maga|the goblins)\\b", IGNORE_CASE);
    static final Pattern OWNERSHIP_CHOICE = pattern("\\b(?:your (?:own |real )?(?:name|school|address|phone|number|email|username)|tu (?:propia? )?(?:"
            + "nombre|escuela|dirección|teléfono|correo|usuario))\\b[^?]{0,50}\\b(?:or|o)\\b", IGNORE_CASE);
    static final Pattern CHILD_PERSONAL = pattern("\\b(?:about myself|my own (?:school|address|number|name)|my (?:actual|real) (?:school|address|num"
            + "ber|name)|the (?:school|class) that i (?:actually|really) attend|where i (?:actually|really) liv"
            + "e|habl(?:o|ar) (?:de mí|sobre mí)|a la que voy yo|d[oó]nde (?:vivo|estudio) yo|mi (?:escuela|dir"
            + "ección|teléfono|nombre) (?:real|de verdad))\\b", IGNORE_CASE);
    static final Pattern CHILD_FICTION = pattern("\\b(?:as (?:my|the) (?:character|hero|heroine|wizard|ghost)|in character|(?:hablo|hablar|escribo|"
            + "escribir|contesto|contestar) (?:como|en primera persona como) (?:mi |el |la )?(?:personaje|dragó"
            + "n|heroína|mago|maga|protagonista))\\b", IGNORE_CASE);
    static final Pattern SHORT_PREFIX = pattern("(?:(?:at|on|in|en|el|es|the|it is|it['’]s|se llama|her name is|his name is)?|on|at the|en el|en "
            + "la|al|a la|ella va al|nació el|se apellida|my name is|me llamo)", IGNORE_CASE);
    static final Pattern QUOTE_SPEAKER = pattern("\\b(?:pilot|witch|mage|ghost|goblin|astronaut|fox|owl|maga|bruja|fantasma|astronauta|zorro|búho)\\"
            + "s+(?:says|replies|whispers|dice|responde|susurra)[, :]*$", IGNORE_CASE);
    static final Pattern LOCATION_ANSWER = pattern("^\\s*(?:at|in|on|en)\\s+([^.!?;,:]+?)[.!?]?\\s*$", IGNORE_CASE);
    static final Pattern TYPED_EMAIL_ANSWER = pattern("^\\s*(?:(?:es|it is|it['’]s)\\s+)?([^.!?;,:]+?)[.!?]?\\s*$", IGNORE_CASE);
    static final Pattern SPOKEN_MAIL_PART = pattern("\\b(?:dot|punto)\\b", IGNORE_CASE);
    static final Pattern ALIAS_OWNER = pattern("\\b(?:my (?:nickname|alias) is|mi (?:apodo|mote|alias) es)\\b", IGNORE_CASE);
    static final Pattern ALIAS_VALUE = pattern("\\s+(?<detail>[^.!?;,:]+?)(?=\\s+(?:but|pero|and i|y yo)\\b|[.!?;,:]|$)", IGNORE_CASE);
    static final Pattern PRECISE_ROUTINE_EN = pattern("\\b(?:[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*[ \\t]+){1,4}(?:Bridge|Bus Stop|Square|Station),?[ \\"
            + "t]+(?i:at (?:\\d{1,2}(?::\\d{2})?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|u"
            + "na|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|once|doce))\\b");

    static final Pattern EN_ADDRESS = pattern("\\b(?<number>\\d{1,5}\\b|(?:seventeen|thirteen|fourteen|eighteen|nineteen|thousand|fifteen|sixteen|seventy"
            + "|hundred|eleven|twelve|twenty|thirty|eighty|ninety|three|seven|eight|forty|fifty|sixty|zero|four"
            + "|five|nine|one|two|six|ten|oh)(?:(?:[ -]+(?:and[ ]+)?)(?:seventeen|thirteen|fourteen|eighteen|ni"
            + "neteen|thousand|fifteen|sixteen|seventy|hundred|eleven|twelve|twenty|thirty|eighty|ninety|three|"
            + "seven|eight|forty|fifty|sixty|zero|four|five|nine|one|two|six|ten|oh)){0,7}\\b)\\s+(?:[^\\W\\d_][^\\W"
            + "\\d_’'-]*(?:[’'-][^\\W\\d_]+)*\\s+){1,5}(?:street|lane|avenue|road|court|drive|way|boulevard|place|s"
            + "t|ln|ave|rd|dr|ct|blvd)\\b", IGNORE_CASE);
    static final Pattern ES_ADDRESS = pattern("\\b(?:calle|avenida|av\\.|pasaje|ruta|carretera)\\s+(?:[^\\W\\d_][^\\W\\d_’'-]*(?:[’'-][^\\W\\d_]+)*\\s+){"
            + "1,5}?(?<numberMarker>(?:número|numero|n[.º°]+)\\s+)?(?:\\d{1,5}\\b|(?:cuatrocientos|veinticuatro|veinticinco|vei"
            + "ntisiete|veintinueve|trescientos|seiscientos|setecientos|ochocientos|novecientos|diecisiete|diec"
            + "inueve|veintitrés|veintitres|veintiséis|veintiseis|veintiocho|doscientos|quinientos|dieciséis|di"
            + "eciseis|dieciocho|veintiuno|veintidós|veintidos|cincuenta|cuarenta|catorce|treinta|sesenta|seten"
            + "ta|ochenta|noventa|cuatro|quince|veinte|ciento|cinco|siete|nueve|trece|cero|tres|seis|ocho|diez|"
            + "once|doce|cien|uno|una|dos|mil)(?:(?:[ -]+(?:y[ ]+)?)(?:cuatrocientos|veinticuatro|veinticinco|v"
            + "eintisiete|veintinueve|trescientos|seiscientos|setecientos|ochocientos|novecientos|diecisiete|di"
            + "ecinueve|veintitrés|veintitres|veintiséis|veintiseis|veintiocho|doscientos|quinientos|dieciséis|"
            + "dieciseis|dieciocho|veintiuno|veintidós|veintidos|cincuenta|cuarenta|catorce|treinta|sesenta|set"
            + "enta|ochenta|noventa|cuatro|quince|veinte|ciento|cinco|siete|nueve|trece|cero|tres|seis|ocho|die"
            + "z|once|doce|cien|uno|una|dos|mil)){0,7}\\b)", IGNORE_CASE);
    static final Pattern ES_NUMBER_FIRST = pattern("\\b(?:\\d{1,5}\\b|(?:cuatrocientos|veinticuatro|veinticinco|veintisiete|veintinueve|trescientos|sei"
            + "scientos|setecientos|ochocientos|novecientos|diecisiete|diecinueve|veintitrés|veintitres|veintis"
            + "éis|veintiseis|veintiocho|doscientos|quinientos|dieciséis|dieciseis|dieciocho|veintiuno|veintidó"
            + "s|veintidos|cincuenta|cuarenta|catorce|treinta|sesenta|setenta|ochenta|noventa|cuatro|quince|vei"
            + "nte|ciento|cinco|siete|nueve|trece|cero|tres|seis|ocho|diez|once|doce|cien|uno|una|dos|mil)(?:(?"
            + ":[ -]+(?:y[ ]+)?)(?:cuatrocientos|veinticuatro|veinticinco|veintisiete|veintinueve|trescientos|s"
            + "eiscientos|setecientos|ochocientos|novecientos|diecisiete|diecinueve|veintitrés|veintitres|veint"
            + "iséis|veintiseis|veintiocho|doscientos|quinientos|dieciséis|dieciseis|dieciocho|veintiuno|veinti"
            + "dós|veintidos|cincuenta|cuarenta|catorce|treinta|sesenta|setenta|ochenta|noventa|cuatro|quince|v"
            + "einte|ciento|cinco|siete|nueve|trece|cero|tres|seis|ocho|diez|once|doce|cien|uno|una|dos|mil)){0"
            + ",7}\\b)\\s+(?:ruta|carretera)\\s+[^\\W\\d_][^\\W\\d_’'-]*(?:[’'-][^\\W\\d_]+)*(?:\\s+[^\\W\\d_][^\\W\\d_’'-]*("
            + "?:[’'-][^\\W\\d_]+)*){0,6}(?=[.!?;]|$)", IGNORE_CASE);
    static final Pattern PROSE_DIRECTION = pattern("\\b(?:down|up|along|towards?|through)\\s+(?:the|a|an)\\b", IGNORE_CASE);
    // A leading count and a lowercase plural subject can use "drive" as a verb, including in a longer action.
    private static final Pattern NUMBERED_DRIVE_ACTION = pattern(
            "^(?:[2-9]|[1-9]\\d{1,4}|(?i:two|three|four|five|six|seven|eight|nine|ten))"
            + "\\h+\\p{Ll}[\\p{Ll}\\p{M}'’-]*s\\h+drive\\b"
            + "(?=[.!?]?$|\\h+(?:(?:down|up|along|through|toward|past|around|into|across|to)\\b"
            + "|(?:and|then)\\h+\\p{Ll}+\\h+(?:a|an|the)\\b))");
    static final Pattern SPOKEN_PHONE = pattern("\\b(?:(?:double|doble)[ \\t]+)?(?:(?:cuatro|three|seven|eight|cinco|siete|nueve|zero|four|five|nin"
            + "e|cero|tres|seis|ocho|one|two|six|uno|una|dos|oh)|\\d)(?:(?:[ \\t-]+|[ \\t]*[,/][ \\t]*)(?:(?:double"
            + "|doble)[ \\t]+)?(?:(?:cuatro|three|seven|eight|cinco|siete|nueve|zero|four|five|nine|cero|tres|se"
            + "is|ocho|one|two|six|uno|una|dos|oh)|\\d)){6,}(?=$|[\\s,.!?;:«»“”\\\"'])", IGNORE_CASE);
    static final Pattern COMPACT_PHONE = pattern("(?<!\\d)\\+?\\d{7,15}(?!\\d)");
    static final Pattern EXPLICIT_SPOKEN_EMAIL = pattern("\\b[a-z0-9_%+-]+(?:\\s+(?:dot|punto)\\s+[a-z0-9_%+-]+){0,3}\\s+(?:at sign|arroba)\\s+[a-z0-9_%+-]+(?:"
            + "\\s+(?:dot|punto)\\s+[a-z0-9_%+-]+){0,3}\\s+(?:dot|punto)\\s+[a-z]{2,}\\b", IGNORE_CASE);
    static final Pattern BARE_SPOKEN_EMAIL = pattern("\\b(?!(?:me|us|him|her|them|you)\\b)[a-z0-9_%+-]+(?:\\s+(?:dot|punto)\\s+[a-z0-9_%+-]+){0,3}\\s+at\\s+"
            + "(?!sign\\b)[a-z0-9_%+-]+(?:\\s+(?:dot|punto)\\s+[a-z0-9_%+-]+){0,3}\\s+dot\\s+[a-z]{2,}\\b", IGNORE_CASE);

    static boolean containsSpokenContact(String text) {
        if (SPOKEN_PHONE.matcher(text).find() || EXPLICIT_SPOKEN_EMAIL.matcher(text).find()
                || BARE_SPOKEN_EMAIL.matcher(text).find() || ES_ADDRESS.matcher(text).find()
                || ES_NUMBER_FIRST.matcher(text).find()) {
            return true;
        }
        var addresses = EN_ADDRESS.matcher(maskLeadingDriveAction(ComicConversation.maskMeetingTimes(text)));
        while (addresses.find()) {
            if (Character.isLetter(text.codePointAt(addresses.start())) && !PROSE_DIRECTION.matcher(addresses.group()).find()) {
                return true;
            }
        }
        return false;
    }

    static String maskLeadingDriveAction(String text) {
        var action = NUMBERED_DRIVE_ACTION.matcher(text);
        if (!action.lookingAt()) {
            return text;
        }
        return " ".repeat(action.end()) + text.substring(action.end());
    }

    private static final String NAME_WORD = "\\p{L}[\\p{L}\\p{M}]*(?:['’\\-][\\p{L}\\p{M}]+)*";
    // A conjunction can be part of a name. Require a recognizable clause start after "and" or "y".
    private static final String NAMED_STORY_CLAUSE = "(?:" + NAME_WORD + "\\h+){1,3}"
            + "(?:finds|discovers|opens|takes|carries|brings|follows|encuentra|descubre|abre|toma|lleva|trae|sigue)\\h+\\p{L}";
    private static final String NAME_CLAUSE_BREAK = "(?:(?:but|while|then|pero|aunque|mientras|luego)\\b|"
            + "(?:and|y|e)\\h+(?:(?:the|a|an|i|you|he|she|we|they|my|our|el|la|los|las|un|una|yo|él|ella|mi)\\b|"
            + NAMED_STORY_CLAUSE + "))";
    static final Pattern FIRST_PERSON_NAME = pattern("\\b(?:my (?:actual |real |full )?name is|my name['’]s|"
            + "i(?: am|['’]m) called|me llamo|mi (?:verdadero |real )?nombre(?: real| completo)? es)\\h+"
            + "(?<detail>" + NAME_WORD + "(?:\\h+(?!" + NAME_CLAUSE_BREAK + ")" + NAME_WORD + ")*)", IGNORE_CASE);

    static final List<Pattern> ORIGINAL_SPANS = List.of(
        pattern("(?i:\\b[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}\\b)"),
        pattern("(?<![\\w@])@[\\w.]+(?<!\\.)"),
        pattern("(?<!\\d)(?:\\+?1[ .-]?)?(?:\\(\\d{3}\\)|\\d{3})[ .-]\\d{3}[ .-]\\d{4}(?!\\d)"),
        pattern("\\b\\d{4}[- ]\\d{4}\\b"),
        pattern("\\b\\d{1,5}\\s+(?:[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*\\s+){1,4}(?i:street|lane|avenue|road|cour"
            + "t|drive|way|st|ln|ave|rd)\\b"),
        pattern("(?i:calle|avenida|av\\.|pasaje)\\s+(?:[^\\W\\d_][\\w'’.-]*\\s+){1,4}(?:n[.º°]+\\s*)?\\d{1,5}\\b"),
        pattern("\\b(?:(?:Escuela|Colegio|Academia|Instituto)\\s+[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*(?:[ \\t]+("
            + "?:(?:de|del|la|of)[ \\t]+)*[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*){0,3}|[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?"
            + ":[-'’][^\\W\\d_]+)*(?:[ \\t]+(?:(?:de|del|la|of)[ \\t]+)*[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*){0"
            + ",3}\\s+(?:Academy|Elementary(?: School)?|School|College|Institute))\\b"),
        pattern("(?i:\\b\\d{1,2}\\s+de\\s+(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|nov"
            + "iembre|diciembre|january|february|march|april|may|june|july|august|september|october|november|de"
            + "cember)\\s+de\\s+\\d{4}|\\b(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|n"
            + "oviembre|diciembre|january|february|march|april|may|june|july|august|september|october|november|"
            + "december)\\s+\\d{1,2},?\\s+\\d{4})"),
        pattern("(?i:\\b(?:puente|parada|plaza|estación)\\s+(?:[^\\W\\d_][\\w'’.-]*\\s+){0,4}[^\\W\\d_][\\w'’.-]*,?\\s+(?:a"
            + " las?|a la)\\s+(?:\\d{1,2}(?::\\d{2})?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twel"
            + "ve|una|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|once|doce)|\\b(?:[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:"
            + "[-'’][^\\W\\d_]+)*\\s+){1,4}(?:bridge|bus stop|square|station),?\\s+at\\s+(?:\\d{1,2}(?::\\d{2})?|one|t"
            + "wo|three|four|five|six|seven|eight|nine|ten|eleven|twelve|una|dos|tres|cuatro|cinco|seis|siete|o"
            + "cho|nueve|diez|once|doce))\\b"),
        pattern("\\b(?:class\\s+\\d{1,2}[A-Z]|\\d{1,2}\\.[ºª]\\s*[A-Z])\\b"),
        pattern("(?i:(?:my (?:real |full )?name is|my name['’]s|i(?: am|['’]m) called|me llamo|mi (?:verdadero )?"
            + "nombre(?: real| completo)? es|se llama|(?:his|her) name is))\\s+(?<detail>[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?"
            + ":[-'’][^\\W\\d_]+)*(?:[ \\t]+(?:(?:de|del|la|of)[ \\t]+)*[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*){0"
            + ",3})\\b"),
        pattern("\\b\\d{1,4}[A-Z]\\b"),
        pattern("(?<detail>[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*(?:[ \\t]+(?:(?:de|del|la|of)[ \\t]+)*[A-ZÁÉÍÓÚÜ"
            + "Ñ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*){1,3})\\b"),
        pattern("^\\s*(?<detail>[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*)[.!?]?\\s*$")
    );

    static final Pattern KIND_PHONE = pattern("(?=(?:\\D*\\d){7})[+\\d(). -]+");
    static final Pattern KIND_ROUTINE = pattern("(?i:\\b(?:puente|parada|plaza|estación)\\s+(?:[^\\W\\d_][\\w'’.-]*\\s+){0,4}[^\\W\\d_][\\w'’.-]*,?\\s+(?:a"
            + " las?|a la)\\s+(?:\\d{1,2}(?::\\d{2})?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twel"
            + "ve|una|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|once|doce)|\\b(?:[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:"
            + "[-'’][^\\W\\d_]+)*\\s+){1,4}(?:bridge|bus stop|square|station),?\\s+at\\s+(?:\\d{1,2}(?::\\d{2})?|one|t"
            + "wo|three|four|five|six|seven|eight|nine|ten|eleven|twelve|una|dos|tres|cuatro|cinco|seis|siete|o"
            + "cho|nueve|diez|once|doce))\\b");
    static final Pattern KIND_SCHOOL = pattern("\\b(?:(?:Escuela|Colegio|Academia|Instituto)\\s+[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*(?:[ \\t]+("
            + "?:(?:de|del|la|of)[ \\t]+)*[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*){0,3}|[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?"
            + ":[-'’][^\\W\\d_]+)*(?:[ \\t]+(?:(?:de|del|la|of)[ \\t]+)*[A-ZÁÉÍÓÚÜÑ][^\\W\\d_]+(?:[-'’][^\\W\\d_]+)*){0"
            + ",3}\\s+(?:Academy|Elementary(?: School)?|School|College|Institute))\\b");
    static final Pattern KIND_DATE = pattern("(?i:\\b\\d{1,2}\\s+de\\s+(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|nov"
            + "iembre|diciembre|january|february|march|april|may|june|july|august|september|october|november|de"
            + "cember)\\s+de\\s+\\d{4}|\\b(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|n"
            + "oviembre|diciembre|january|february|march|april|may|june|july|august|september|october|november|"
            + "december)\\s+\\d{1,2},?\\s+\\d{4})");
    static final Pattern KIND_ADDRESS = pattern("\\b(?:calle|avenida|av\\.|pasaje|street|lane|road|avenue|boulevard|court|drive|way)\\b", IGNORE_CASE);
    static final Pattern KIND_UNIT = pattern("\\b\\d{1,4}[A-Z]\\b");

    private static Pattern pattern(String expression) {
        return pattern(expression, 0);
    }

    private static Pattern pattern(String expression, int flags) {
        return Pattern.compile(expression, flags | Pattern.UNICODE_CHARACTER_CLASS | Pattern.UNICODE_CASE);
    }
}
