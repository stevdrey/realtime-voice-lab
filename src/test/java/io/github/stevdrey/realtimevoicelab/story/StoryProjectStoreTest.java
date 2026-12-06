package io.github.stevdrey.realtimevoicelab.story;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class StoryProjectStoreTest {
    @TempDir Path directory;

    @Test
    void savesOnlyStoryContentAndReloadsEditsInOrderFromANewStore() throws IOException {
        var folder = directory.resolve("stories");
        var store = new StoryProjectStore(folder);
        assertEquals(List.of(), store.names());
        assertFalse(Files.exists(folder));
        var original = new Storyboard.Project(List.of(new Storyboard.Character(1, "Zorro de papel"),
                new Storyboard.Scene(9, "Jardín lunar"), new Storyboard.Panel(21, 9, "Brilla una estrella"),
                new Storyboard.Panel(11, 9, "Se apaga el farol"),
                new Storyboard.Dialogue(27, 21, 1, "¡Mira la estrella!")));
        store.save(" Jardín Lunar ", original, false);

        var reopened = new StoryProjectStore(folder);
        assertEquals(List.of("jardín lunar"), reopened.names());
        assertEquals(original, reopened.load("JARDI\u0301N LUNAR"));
        var json = new ObjectMapper().readTree(Files.readAllBytes(folder.resolve("story-jardín lunar.json")));
        assertEquals(List.of("version", "items"), json.properties().stream().map(e -> e.getKey()).toList());
        assertEquals(1, json.get("version").intValue());
        assertEquals(1, json.get("items").get(4).get("speakerId").longValue());

        var revised = new Storyboard.Project(List.of(new Storyboard.Scene(2, "Bosque azul")));
        assertThrows(IOException.class, () -> store.save("jardín lunar", revised, false));
        assertEquals(original, reopened.load("jardín lunar"));
        store.save("jardín lunar", revised, true);
        assertEquals(revised, reopened.load("jardín lunar"));

        reopened.delete("Jardín Lunar");
        assertEquals(List.of(), store.names());
        assertThrows(StoryProjectStore.InvalidProjectException.class, () -> store.load("jardín lunar"));
    }

    @Test
    void rejectsUnreopenableTextBeforeCreatingOrReplacingAProject() throws IOException {
        var folder = directory.resolve("stories");
        var store = new StoryProjectStore(folder);
        var original = new Storyboard.Project(List.of(new Storyboard.Scene(1, "Moon Garden")));
        var ambiguous = new Storyboard.Project(List.of(new Storyboard.Character(1, "Paper fox"),
                new Storyboard.Scene(2, "Forest School")));

        var failure = assertThrows(StoryProjectStore.ProjectPrivacyException.class,
                () -> store.save("Moon story", ambiguous, false));
        assertTrue(failure.getMessage().contains("Review the scene details"));
        assertFalse(failure.getMessage().contains("Forest School"));
        assertFalse(Files.exists(folder));

        store.save("Moon story", original, false);
        assertThrows(StoryProjectStore.ProjectPrivacyException.class, () -> store.save("Moon story", ambiguous, true));
        assertEquals(original, store.load("Moon story"));
        try (var paths = Files.list(folder)) {
            assertEquals(List.of(folder.resolve("story-moon story.json")), paths.toList());
        }
    }

    @Test
    void concurrentNewProjectCommitsPublishExactlyOneCompleteFile() throws Exception {
        var target = directory.resolve("story-moon garden.json");
        int writers = 8;
        var staged = new CountDownLatch(writers);
        var commit = new CountDownLatch(1);
        var results = new ArrayList<Future<String>>();

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int writer = 0; writer < writers; writer++) {
                var story = "{\"version\":1,\"items\":[{\"kind\":\"SCENE\",\"id\":1,\"parentId\":0,"
                        + "\"speakerId\":0,\"text\":\"Moon garden " + writer + "\"}]}";
                results.add(workers.submit(() -> {
                    try {
                        StagedFile.write(target, ".rvl-story-", false, output -> {
                            output.write(story.getBytes(StandardCharsets.UTF_8));
                            staged.countDown();
                            try {
                                assertTrue(commit.await(5, TimeUnit.SECONDS), "Writers did not start committing");
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IOException(interrupted);
                            }
                        });
                        return story;
                    } catch (FileAlreadyExistsException lostRace) {
                        return null;
                    }
                }));
            }
            try {
                assertTrue(staged.await(5, TimeUnit.SECONDS), "Writers did not finish staging");
                assertFalse(Files.exists(target));
            } finally {
                commit.countDown();
            }

            var winners = new ArrayList<String>();
            for (var result : results) {
                var story = result.get(5, TimeUnit.SECONDS);
                if (story != null) {
                    winners.add(story);
                }
            }
            assertEquals(1, winners.size());
            assertEquals(winners.getFirst(), Files.readString(target));
            assertEquals(1, new StoryProjectStore(directory).load("Moon Garden").items().size());
        }
        try (var paths = Files.list(directory)) {
            assertEquals(List.of(target), paths.toList());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "version", "duplicate key", "unknown field", "missing field", "null primitive", "duplicate id",
            "invalid parent", "invalid speaker", "unknown kind", "numeric kind", "empty", "oversize", "trailing data"
    })
    void rejectsInvalidProjectFiles(String fault) throws IOException {
        var valid = """
                {"version":1,"items":[
                  {"kind":"CHARACTER","id":1,"parentId":0,"speakerId":0,"text":"Paper fox"},
                  {"kind":"SCENE","id":2,"parentId":0,"speakerId":0,"text":"Moon garden"},
                  {"kind":"PANEL","id":3,"parentId":2,"speakerId":0,"text":"A lantern shines"},
                  {"kind":"DIALOGUE","id":4,"parentId":3,"speakerId":1,"text":"Hello!"}
                ]}
                """;
        var invalid = switch (fault) {
            case "version" -> valid.replace("\"version\":1", "\"version\":2");
            case "duplicate key" -> valid.replace("\"version\":1", "\"version\":1,\"version\":1");
            case "unknown field" -> valid.replace("\"version\":1", "\"version\":1,\"transcript\":[]");
            case "missing field" -> valid.replace("\"speakerId\":1,", "");
            case "null primitive" -> valid.replace("\"parentId\":0", "\"parentId\":null");
            case "duplicate id" -> valid.replace("\"id\":4", "\"id\":2");
            case "invalid parent" -> valid.replace("\"parentId\":3", "\"parentId\":1");
            case "invalid speaker" -> valid.replace("\"speakerId\":1", "\"speakerId\":2");
            case "unknown kind" -> valid.replace("\"SCENE\"", "\"CHAPTER\"");
            case "numeric kind" -> valid.replace("\"SCENE\"", "1");
            case "empty" -> "{\"version\":1,\"items\":[]}";
            case "oversize" -> " ".repeat(256 * 1024) + valid;
            case "trailing data" -> valid + "{}";
            default -> throw new AssertionError(fault);
        };
        Files.writeString(directory.resolve("story-demo.json"), invalid);
        var store = new StoryProjectStore(directory);
        assertThrows(StoryProjectStore.InvalidProjectException.class, () -> store.load("demo"));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void blocksPathTraversalAndDoesNotFollowProjectSymlinks() throws IOException {
        var outside = Files.writeString(directory.resolve("outside.json"), "unchanged");
        var root = Files.createDirectory(directory.resolve("stories"));
        Files.createSymbolicLink(root.resolve("story-alias.json"), outside);
        var store = new StoryProjectStore(root);
        var project = new Storyboard.Project(List.of(new Storyboard.Scene(1, "Moon garden")));
        assertEquals(List.of(), store.names());
        assertThrows(IllegalArgumentException.class, () -> store.save("../outside", project, false));
        assertThrows(IOException.class, () -> store.save("alias", project, true));
        assertThrows(IOException.class, () -> store.load("alias"));
        assertThrows(IOException.class, () -> store.delete("alias"));
        assertEquals("unchanged", Files.readString(outside));
    }

    @Test
    void acceptsAFullLengthNameWhoseLowercaseWouldGrow() throws IOException {
        var name = "\u0130" + "a".repeat(StoryProjectStore.MAX_NAME_LENGTH - 1);
        var normalized = StoryProjectStore.normalizeName(name);
        assertEquals(StoryProjectStore.MAX_NAME_LENGTH, normalized.length());
        var store = new StoryProjectStore(directory);
        var project = new Storyboard.Project(List.of(new Storyboard.Scene(1, "Moon garden")));
        store.save(name, project, false);
        assertEquals(List.of(normalized), store.names());
        assertEquals(project, store.load(name));
        assertThrows(FileAlreadyExistsException.class, () -> store.save(normalized, project, false));
        assertThrows(IllegalArgumentException.class, () -> store.save(name + "a", project, false));
        store.delete(normalized);
        assertEquals(List.of(), store.names());

        store.save("İz", project, false);
        assertEquals(List.of("i\u0307z"), store.names(), "Short names keep the original Unicode mapping");
        assertEquals(project, store.load("I\u0307z"));
    }

    @Test
    void listsOnlyNamesThatOpenTheSameFile() throws IOException {
        var store = new StoryProjectStore(directory);
        var project = new Storyboard.Project(List.of(new Storyboard.Scene(1, "Moon garden")));
        store.save("cafe", project, false);
        Files.copy(directory.resolve("story-cafe.json"), directory.resolve("story-cafe\u0301.json"));
        assumeFalse(Files.exists(directory.resolve("story-café.json")), "Needs distinct NFC and NFD filenames");
        assertEquals(List.of("cafe"), store.names());
        store.save("Café", project, false);
        assertEquals(List.of("cafe", "café"), store.names());
        assertEquals(project, store.load("Cafe\u0301"));
        store.delete("café");
        assertTrue(Files.exists(directory.resolve("story-cafe\u0301.json")));
    }

    @Test
    void reportsUnsupportedAtomicCreationAndRemovesTheStagingFile() throws IOException {
        try (var filesystem = FileSystems.newFileSystem(directory.resolve("storage.zip"), Map.of("create", "true"))) {
            var folder = filesystem.getPath("/stories");
            var store = new StoryProjectStore(folder);
            var project = new Storyboard.Project(List.of(new Storyboard.Scene(1, "Moon garden")));
            var failure = assertThrows(StoryProjectStore.ProjectPublicationException.class,
                    () -> store.save("Moon Garden", project, false));
            assertTrue(failure.getMessage().contains("hard-link support"));
            try (var files = Files.list(folder)) {
                assertEquals(List.of(), files.toList());
            }
        }
    }
}
