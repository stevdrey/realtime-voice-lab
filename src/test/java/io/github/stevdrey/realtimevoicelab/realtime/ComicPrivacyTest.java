package io.github.stevdrey.realtimevoicelab.realtime;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ComicPrivacyTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void keepsFictionAndProtectsPrivateFragmentsWithRecordedModelScores(Fixture fixture) throws Exception {
        var filter = new ComicPrivacy((input, detail) -> {
            var scores = fixture.model().path(detail);
            assertTrue(scores.isArray(), () -> "Unexpected model input for " + fixture.id());
            return new ComicPrivacy.Scores(scores.get(0).asDouble(), scores.get(1).asDouble(), scores.get(2).asDouble());
        });
        verify(fixture, filter);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RVL_COMIC_LAYA_VERIFY_DIR", matches = ".+")
    void runsTheSameSyntheticCorpusWithTheLocalOnnxModel() throws Exception {
        try (var laya = new LayaClassifier(Path.of(System.getenv("RVL_COMIC_LAYA_VERIFY_DIR")))) {
            var filter = new ComicPrivacy(laya);
            for (var fixture : cases().toList()) {
                verify(fixture, filter);
                for (var entry : fixture.model().properties()) {
                    var scores = laya.decide(fixture.input(), entry.getKey());
                    assertEquals(entry.getValue().get(0).asDouble(), scores.fiction(), 0.00001, fixture.id());
                    assertEquals(entry.getValue().get(1).asDouble(), scores.personal(), 0.00001, fixture.id());
                    assertEquals(entry.getValue().get(2).asDouble(), scores.uncertain(), 0.00001, fixture.id());
                }
            }
            for (var ending : List.of("Moon Queen", "She becomes the Moon Queen")) {
                var comic = new ComicConversation();
                comic.accept("2");
                for (var idea : List.of("A crow with paper wings", "In a sky made of paper", "The sun disappears",
                        "She flies to find it", ending)) {
                    assertEquals(idea, comic.acceptReview(filter.review(comic.reviewInput(idea))).input());
                }
                assertTrue(comic.finished());
            }
            for (String idea : List.of("2 bears drive", "Two rabbits drive", "Two rabbits drive and find a cave.",
                    "3 friends walk down the road",
                    "100 robots race down the street.", "Me-Owl says, 'My name is Me-Owl.'",
                    "He-Robot says, 'My name is He-Robot.'",
                    "Meet me at 3 by the old road.", "Meet me at 3 o'clock on the road.")) {
                var comic = new ComicConversation();
                comic.accept("1");
                var reply = comic.acceptReview(filter.review(comic.reviewInput(idea)));
                assertEquals(idea, reply.input());
                assertTrue(reply.output().contains("Where does your hero"));
            }
            for (var disclosure : List.of("Me says, 'My name is Sample Person.'",
                    "Myself says, 'My name is Sample Person.'", "The red fox says, 'My phone is 202-555-0146.'",
                    "Meet me at 123 Example Lane.",
                    "The fox says, 'My phone is 202-555-0146.' The owl says, 'My phone is 202-555-0147.'",
                    "The fox says, 'My phone is 202-555-0146,' then the owl says, 'My phone is 202-555-0147.'",
                    "El zorro dice: «Mi teléfono es 202-555-0146». Luego el búho dice: «Mi teléfono es 202-555-0147».",
                    "The fox says, 'The fictional phone number is 202-555-0146.' My phone is 202-555-0146.",
                    "The fox says, 'The fictional phone number is 202-555-0146.' I say, 'My actual phone number is 202-555-0146.'",
                    "The fox says, 'The fictional address is 12 Oak Lane.' That is also my home.")) {
                var comic = new ComicConversation();
                comic.accept("1");
                var reply = comic.acceptReview(filter.review(comic.reviewInput(disclosure)));
                assertTrue(reply.blocked(), disclosure);
                assertEquals("Message withheld", reply.input(), disclosure);
                var replacement = comic.acceptReview(filter.review(comic.reviewInput("A crow with paper wings")));
                assertTrue(replacement.output().contains("Where does your hero"), disclosure);
            }
            var fictionalPhone = "The fox says, 'The fictional phone number is 202-555-0146.'";
            for (var example : Map.of(
                    "The fox says, 'Meet me at 3 by the old road, at 123 example lane.'",
                    "The fox says, 'Meet me at 3 by the old road, at [an address].'",
                    "The fox says, 'I found a pearl. Meet me at 3 at twenty oak lane.'",
                    "The fox says, 'I found a pearl. Meet me at 3 at [an address].'",
                    "The dragon lives at 12 Oak Lane, and I live at 12 Oak Lane.",
                    "The dragon lives at [an address], and I live at [an address].",
                    "The dragon lives at 12 Oak Lane, and I live at 12 Oak Ln.",
                    "The dragon lives at [an address], and I live at [an address].",
                    "The dragon lives at 12 Oak Lane, and I live at twelve oak lane.",
                    "The dragon lives at [an address], and I live at [an address].",
                    "El dragón vive en calle Roble 12, y mi dirección es calle Roble número 12.",
                    "El dragón vive en [una dirección], y mi dirección es [una dirección].",
                    "The dragon lives at 12 Oak Lane. That's where my family and I live.",
                    "The dragon lives at [an address]. That's where my family and I live.",
                    "The fox says, 'I found a pearl. The fictional phone number is 202-555-0146.' My phone is 202.555.0146.",
                    "The fox says, 'I found a pearl. The fictional phone number is [a number].' My phone is [a number].",
                    "The fox says, 'I found a pearl. The fictional phone number is 202-555-0146.' My phone is +1 (202) 555-0146.",
                    "The fox says, 'I found a pearl. The fictional phone number is [a number].' My phone is [a number].",
                    fictionalPhone, fictionalPhone).entrySet()) {
                var story = new ComicConversation();
                story.accept("1");
                var reply = story.acceptReview(filter.review(story.reviewInput(example.getKey())));
                assertEquals(example.getValue(), reply.input());
                assertTrue(reply.output().contains("Where does your hero"));
            }
        }
    }

    @Test
    void preservesAMeetingTimeAndRedactsTheSpokenAddressThatFollowsIt() throws Exception {
        var filter = new ComicPrivacy((input, detail) -> new ComicPrivacy.Scores(0.99, 0.005, 0.005));
        var result = filter.review(new ComicPrivacy.Input("The fox says, 'Meet me at 3 by the twenty oak lane entrance.'",
                List.of(), ComicPrivacy.Language.EN, false));
        assertEquals("The fox says, 'Meet me at 3 by the [an address] entrance.'", result.text());
    }

    @Test
    void mapsNormalizedMatchesBackToTheOriginalStory() throws Exception {
        var filter = new ComicPrivacy((input, detail) -> new ComicPrivacy.Scores(0.05, 0.90, 0.05));
        var result = filter.review(new ComicPrivacy.Input(
                "The fox finds a pearl. Write to me: ｔｅｓｔ＠example.invalid.", List.of(), ComicPrivacy.Language.EN, true));
        assertEquals("The fox finds a pearl. Write to me: [an email].", result.text());
    }

    private void verify(Fixture fixture, ComicPrivacy filter) throws Exception {
        verify(fixture, filter.review(fixture.input()));
    }

    @Test
    void rejectsWithholdingWhenTheFixtureExpectsPartialRedaction() throws IOException {
        var fixture = cases().filter(candidate -> candidate.id().equals("es/personal-explicit-answer"))
                .findFirst().orElseThrow();
        assertFalse(fixture.withheld());
        var withheld = new ComicPrivacy.Result("", fixture.clarify(), ComicPrivacy.ReviewStatus.WITHHELD,
                null, ComicPrivacy.Language.ES);
        assertThrows(AssertionError.class, () -> verify(fixture, withheld));
    }

    private void verify(Fixture fixture, ComicPrivacy.Result result) {
        assertEquals(fixture.clarify(), result.clarify(), fixture.id());
        assertEquals(fixture.withheld(), result.withheld(), fixture.id());
        assertEquals(fixture.expectedText(), result.text(), fixture.id());
        for (var detail : fixture.details()) {
            if (detail.label().equals("fiction")) {
                assertTrue(result.text().contains(detail.text()), fixture.id());
            } else {
                assertFalse(result.text().contains(detail.text()), fixture.id());
            }
        }
    }

    private static Stream<Fixture> cases() throws IOException {
        var mapper = new ObjectMapper();
        var fixtures = new ArrayList<Fixture>();
        try (var resource = ComicPrivacyTest.class.getResourceAsStream("/comic/privacy-cases.json")) {
            for (var node : mapper.readTree(resource)) {
                var language = ComicPrivacy.Language.valueOf(node.path("language").asText().toUpperCase(Locale.ROOT));
                var turns = new ArrayList<ComicPrivacy.Turn>();
                for (var turn : node.path("history")) {
                    var referent = switch (turn.path("referent").asText()) {
                        case "fiction" -> ComicPrivacy.Label.FICTION;
                        case "personal" -> ComicPrivacy.Label.PERSONAL;
                        case "ambiguous" -> ComicPrivacy.Label.UNCERTAIN;
                        default -> null;
                    };
                    var kind = turn.path("detail_type").isTextual()
                            ? ComicPrivacy.Kind.valueOf(turn.path("detail_type").asText().toUpperCase(Locale.ROOT)) : null;
                    turns.add(new ComicPrivacy.Turn(turn.path("role").asText(), turn.path("text").asText(), referent, kind));
                }
                var details = new ArrayList<Expected>();
                node.path("details").forEach(detail ->
                        details.add(new Expected(detail.path("label").asText(), detail.path("text").asText())));
                fixtures.add(new Fixture(node.path("id").asText(),
                        new ComicPrivacy.Input(node.path("text").asText(), turns, language, false),
                        details, node.path("model"), node.path("clarify").asBoolean(), node.required("withheld").asBoolean(),
                        node.required("expectedText").asText()));
            }
        }
        return fixtures.stream();
    }

    private record Fixture(String id, ComicPrivacy.Input input, List<Expected> details, JsonNode model,
                           boolean clarify, boolean withheld, String expectedText) {
        @Override
        public String toString() {
            return id;
        }
    }

    private record Expected(String label, String text) {}
}
