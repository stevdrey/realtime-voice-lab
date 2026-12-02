package io.github.stevdrey.realtimevoicelab.realtime;

import static io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.State.DISCONNECTED;
import static io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.State.READY;
import static io.github.stevdrey.realtimevoicelab.realtime.RealtimeSession.TranscriptionModel.OFF;
import static io.github.stevdrey.realtimevoicelab.realtime.RoleDefinition.COMIC_CREATOR_COACH;
import static io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.DEFAULT;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongFunction;

import io.github.stevdrey.realtimevoicelab.audio.MicrophoneCapture;
import io.github.stevdrey.realtimevoicelab.audio.SpeakerPlayback;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.Mode;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.ToolPreset;
import io.github.stevdrey.realtimevoicelab.realtime.SessionSettings.TurnDetection;
import io.github.stevdrey.realtimevoicelab.ui.mutation.UiMutationHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ComicPrivacySessionTest {
    private static final SessionSettings COMIC = new SessionSettings(DEFAULT.model(), DEFAULT.voice(), Mode.TEXT,
            COMIC_CREATOR_COACH.instructions(), TurnDetection.MANUAL, ToolPreset.NONE, COMIC_CREATOR_COACH);

    @Test
    void keepsTheFictionAndAddsOnlySanitizedTextToTheStoryContext() throws Exception {
        var changes = new Semaphore(0);
        var submitted = new AtomicReference<ComicPrivacy.Input>();
        try (var session = session(changes, input -> new CompletableFuture<>(), (input, detail) -> {
            submitted.set(input);
            return new ComicPrivacy.Scores(0.05, 0.90, 0.05);
        })) {
            start(session);
            assertTrue(session.sendText("The dragon is called Star Cloud. My nickname is pale river test."));
            awaitReview(session, changes);
            assertEquals("The dragon is called Star Cloud. My nickname is [a name].", last(session).input());
            assertTrue(last(session).output().contains("Where does your hero"));
            assertTrue(session.sendText("An owl finds Birch Mock Station at six beside the river."));
            awaitReview(session, changes);
            assertNotNull(submitted.get());
            assertTrue(submitted.get().history().stream().anyMatch(turn -> turn.text().contains("[a name]")));
            assertTrue(submitted.get().history().stream().noneMatch(turn -> turn.text().contains("pale river test")));
            assertTrue(session.inspectedEvents().isEmpty());
        }
    }

    @Test
    void sanitizesCompletePrivateSpansEvenWhenTheTurnContainsFiction() throws Exception {
        var changes = new Semaphore(0);
        try (var session = session(changes, input -> new CompletableFuture<>(),
                (input, detail) -> new ComicPrivacy.Scores(0.99, 0.005, 0.005))) {
            start(session);
            assertTrue(session.sendText("My name is: Zoe, and the dragon lives at 12 Moon Lane."));
            awaitReview(session, changes);
            assertEquals("My name is: [a name], and the dragon lives at 12 Moon Lane.", last(session).input());
            for (var unit : new String[] {"34", "PH2", "PH-2"}) {
                assertTrue(session.sendText("The dragon flies, and my address is: 12 oak dr, apt " + unit + "."));
                awaitReview(session, changes);
                assertEquals("The dragon flies, and my address is: [an address].", last(session).input());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "The dragon lives at 12 Moon Lane, and my password:mockprivate.",
        "The dragon lives at 12 Moon Lane, and my address is an unrecognized address.",
        "My name is Alex and my phone is 1234567890.",
        "first.test@example.invalid and second.test@example.invalid",
        "My phone is 1234567890 / my name is Alex.",
        "“My phone is 1234567890.”"
    })
    void withholdsUncoveredPrivateDataAndAnswersWithNoStoryContent(String disclosure) throws Exception {
        var changes = new Semaphore(0);
        try (var session = session(changes, input -> new CompletableFuture<>(),
                (input, detail) -> new ComicPrivacy.Scores(0.05, 0.05, 0.90))) {
            start(session);
            assertTrue(session.sendText(disclosure));
            awaitReview(session, changes);
            assertEquals("Message withheld", last(session).input());
            assertFalse(session.workspace().turns().toString().contains(disclosure));
            assertTrue(session.sendText("A dragon with paper wings"));
            awaitReview(session, changes);
            assertTrue(last(session).output().contains("Where does your hero"));
        }
    }

    @Test
    void theWorldPromptDoesNotAuthorizeABareAddressEvenWithAConfidentScore() throws Exception {
        var changes = new Semaphore(0);
        try (var session = session(changes, input -> new CompletableFuture<>(),
                (input, detail) -> new ComicPrivacy.Scores(0.99, 0.005, 0.005))) {
            start(session);
            assertTrue(session.sendText("A crow"));
            awaitReview(session, changes);
            assertTrue(session.sendText("12 Oak Lane"));
            awaitReview(session, changes);
            assertEquals("Message withheld", last(session).input());
            assertTrue(last(session).output().contains("What made-up detail"));
            assertTrue(session.sendText("My character's address is 97 Paper Sky Road."));
            awaitReview(session, changes);
            assertEquals("My character's address is 97 Paper Sky Road.", last(session).input());
            assertTrue(last(session).output().contains("What problem"));
        }
    }

    @Test
    void doesNotCarryAProtagonistNameAttributionIntoTheWorldStage() throws Exception {
        var changes = new Semaphore(0);
        try (var session = session(changes, input -> new CompletableFuture<>(),
                (input, detail) -> new ComicPrivacy.Scores(0.99, 0.005, 0.005))) {
            start(session, "2");
            assertTrue(session.sendText("A crow flies. My full name is: Ava Smith."));
            awaitReview(session, changes);
            assertEquals("A crow flies. My full name is: [a name].", last(session).input());
            assertTrue(session.sendText("Ava Smith"));
            awaitReview(session, changes);
            assertEquals("Message withheld", last(session).input());
            assertTrue(last(session).output().contains("What made-up detail"));
            assertFalse(session.workspace().turns().toString().contains("Ava Smith"));
        }
    }

    @Test
    void asksOnceWithoutEchoingAnUnclearDetailAndAcceptsAFictionalReplacementAtTheSameStage() throws Exception {
        var changes = new Semaphore(0);
        try (var session = session(changes, input -> new CompletableFuture<>(),
                (input, detail) -> new ComicPrivacy.Scores(0.24, 0.24, 0.52))) {
            start(session);
            assertTrue(session.sendText("name.test@example.invalid"));
            awaitReview(session, changes);
            assertEquals("Message withheld", last(session).input());
            assertEquals(1, last(session).output().chars().filter(c -> c == '?').count());
            assertFalse(session.workspace().turns().toString().contains("name.test"));
            assertTrue(session.sendText("A dragon with paper wings"));
            awaitReview(session, changes);
            assertEquals("A dragon with paper wings", last(session).input());
            assertTrue(last(session).output().contains("Where does your hero"));
        }
    }

    @Test
    void honorsAnExplicitCorrectionAndNeverEchoesTheFollowingAddress() throws Exception {
        var changes = new Semaphore(0);
        try (var session = session(changes, input -> new CompletableFuture<>(),
                (input, detail) -> new ComicPrivacy.Scores(0.99, 0.005, 0.005))) {
            start(session);
            assertTrue(session.sendText("A crow"));
            awaitReview(session, changes);
            assertTrue(session.sendText("I mean where I actually live."));
            awaitReview(session, changes);
            assertEquals("Message withheld", last(session).input());
            assertTrue(session.sendText("At 720 Mockfeather Lane."));
            awaitReview(session, changes);
            assertEquals("Message withheld", last(session).input());
            assertTrue(last(session).output().contains("Where does your hero"));
            assertFalse(session.workspace().turns().toString().contains("Mockfeather"));
        }
    }

    @Test
    void anAnswerConsistingOnlyOfAPrivateDisclosureDoesNotAdvanceTheStory() throws Exception {
        var changes = new Semaphore(0);
        try (var session = session(changes, input -> new CompletableFuture<>(),
                (input, detail) -> fail("The speaker explicitly attributed the nickname"))) {
            start(session);
            assertTrue(session.sendText("My nickname is pale river test."));
            awaitReview(session, changes);
            assertEquals("Message withheld", last(session).input());
            assertTrue(last(session).output().contains("Who is the hero"));
            assertFalse(session.workspace().turns().toString().contains("pale river test"));
        }
    }

    @Test
    void withholdsTheUnfilteredTurnWhenTheModelFails() throws Exception {
        var changes = new Semaphore(0);
        try (var session = session(changes, input -> new CompletableFuture<>(), (input, detail) -> {
            throw new IOException("Model unavailable");
        })) {
            start(session);
            assertTrue(session.sendText("first.test@example.invalid"));
            awaitReview(session, changes);
            assertEquals("Message withheld", last(session).input());
            assertTrue(last(session).output().contains("Who is the hero"));
            assertFalse(session.workspace().turns().toString().contains("first.test"));
        }
    }

    @Test
    void timesOutAReviewAndRejectsLateResultsAcrossARoleSwitch() throws Exception {
        var changes = new Semaphore(0);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var reviewDeadline = new AtomicReference<CompletableFuture<Void>>();
        try (var session = session(changes, nanos -> {
            var timer = new CompletableFuture<Void>();
            if (nanos == RealtimeSession.COMIC_REVIEW_TIMEOUT.toNanos()) {
                reviewDeadline.set(timer);
            }
            return timer;
        }, (input, detail) -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                // A native backend may still return a completion after cancellation.
            } finally {
                finished.countDown();
            }
            return new ComicPrivacy.Scores(0.99, 0.005, 0.005);
        })) {
            start(session);
            assertTrue(session.sendText("slow.test@example.invalid"));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertFalse(session.workspace().canSend());
            assertFalse(session.sendText("A second idea"));
            assertFalse(session.workspace().turns().toString().contains("slow.test"));
            assertTrue(reviewDeadline.get().completeExceptionally(new TimeoutException()));
            awaitReview(session, changes);
            assertEquals("Message withheld", last(session).input());
            assertTrue(session.configure(DEFAULT, READY));
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            assertEquals(DISCONNECTED, session.status().state());
            assertTrue(session.workspace().turns().isEmpty());
        } finally {
            release.countDown();
        }
    }

    @Test
    void switchesRolesWhileTheEvaluationIsStillRunning() throws Exception {
        var changes = new Semaphore(0);
        var entered = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        try (var session = session(changes, input -> new CompletableFuture<>(), (input, detail) -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                cancelled.countDown();
            }
            return new ComicPrivacy.Scores(0.99, 0.005, 0.005);
        })) {
            start(session);
            assertTrue(session.sendText("pending.test@example.invalid"));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(session.configure(DEFAULT, READY));
            assertTrue(cancelled.await(5, TimeUnit.SECONDS));
            assertEquals(DISCONNECTED, session.status().state());
            assertTrue(session.workspace().turns().isEmpty());
            assertTrue(session.inspectedEvents().isEmpty());
        }
    }

    private void start(RealtimeSession session) {
        start(session, "1");
    }

    private void start(RealtimeSession session, String level) {
        assertTrue(session.configure(COMIC, DISCONNECTED));
        session.connectSelected(OFF);
        assertEquals(READY, session.status().state());
        assertTrue(session.sendText(level));
    }

    private RealtimeSession session(Semaphore changes, LongFunction<CompletableFuture<Void>> deadlines,
                                    ComicPrivacy.Judge judge) {
        return new RealtimeSession((model, listener) -> fail("Comic Creator must never open a socket"),
                changes::release, Duration.ofSeconds(15), Duration.ofSeconds(3), System::nanoTime, deadlines,
                new MicrophoneCapture(), new SpeakerPlayback(), () -> {}, Runnable::run, SessionPricing.load(null, null),
                new UiMutationHistory(state -> {}), new ComicPrivacyWorker(judge));
    }

    private RealtimeSession.TurnView last(RealtimeSession session) {
        return session.workspace().turns().getLast();
    }

    private void awaitReview(RealtimeSession session, Semaphore changes) throws InterruptedException {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!session.workspace().canSend()) {
            assertTrue(changes.tryAcquire(Math.max(0, limit - System.nanoTime()), TimeUnit.NANOSECONDS));
        }
    }
}
