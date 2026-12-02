package io.github.stevdrey.realtimevoicelab.realtime;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
        }
    }

    @Test
    void mapsNormalizedMatchesBackToTheOriginalStory() throws Exception {
        var filter = new ComicPrivacy((input, detail) -> new ComicPrivacy.Scores(0.05, 0.90, 0.05));
        var result = filter.review(new ComicPrivacy.Input(
                "The fox finds a pearl. Write to me: ｔｅｓｔ＠example.invalid.", List.of(), ComicPrivacy.Language.EN, true));
        assertEquals("The fox finds a pearl. Write to me: [an email].", result.text());
    }

    private void verify(Fixture fixture, ComicPrivacy filter) throws Exception {
        var result = filter.review(fixture.input());
        assertEquals(fixture.clarify(), result.clarify(), fixture.id());
        if (!result.withheld() || fixture.expectedText().isEmpty()) {
            assertEquals(fixture.expectedText(), result.text(), fixture.id());
        }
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
                        details, node.path("model"), node.path("clarify").asBoolean(), node.path("expectedText").asText()));
            }
        }
        return fixtures.stream();
    }

    private record Fixture(String id, ComicPrivacy.Input input, List<Expected> details, JsonNode model,
                           boolean clarify, String expectedText) {
        @Override
        public String toString() {
            return id;
        }
    }

    private record Expected(String label, String text) {}
}
