package io.github.stevdrey.realtimevoicelab.story;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Item;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Kind;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Project;

/** Versioned, explicitly saved story content. Call disk operations off the FX thread. */
public final class StoryProjectStore {
    public static final int MAX_NAME_LENGTH = 40;
    private static final int VERSION = 1;
    private static final int MAX_BYTES = 256 * 1024;
    private static final String PREFIX = "story-";
    private static final String SUFFIX = ".json";
    private static final Pattern NAME = Pattern.compile("[\\p{L}0-9][\\p{L}\\p{M}0-9 _-]*");
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .build();

    private final Path directory;

    public StoryProjectStore(Path directory) {
        this.directory = directory;
    }

    public static String normalizeName(String name) {
        var source = Normalizer.normalize(name.strip(), Normalizer.Form.NFC);
        var normalized = lower(source);
        if (source.length() <= MAX_NAME_LENGTH && normalized.length() > MAX_NAME_LENGTH) {
            // Keep existing filenames. Only fold a dotted I to plain i when its expansion would exceed the limit.
            normalized = lower(source.replace('\u0130', 'i'));
        }
        if (normalized.length() > MAX_NAME_LENGTH || !NAME.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Use 1–40 letters, digits, spaces, hyphens or underscores, starting with a letter or digit.");
        }
        return normalized;
    }

    private static String lower(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
    }

    public List<String> names() throws IOException {
        try (var paths = Files.list(directory)) {
            return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .map(path -> path.getFileName().toString())
                    .filter(file -> file.startsWith(PREFIX) && file.endsWith(SUFFIX))
                    .map(file -> file.substring(PREFIX.length(), file.length() - SUFFIX.length()))
                    // Only list names that resolve back to the same file when opened or deleted.
                    .filter(name -> name.length() <= MAX_NAME_LENGTH && NAME.matcher(name).matches() && name.equals(name.strip())
                            && name.equals(lower(name)))
                    .distinct().sorted().toList();
        } catch (NoSuchFileException missing) {
            return List.of();
        }
    }

    public Project load(String name) throws IOException {
        var path = projectPath(name);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new InvalidProjectException();
        }
        byte[] content;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            content = input.readNBytes(MAX_BYTES + 1);
        }
        if (content.length > MAX_BYTES) {
            throw new InvalidProjectException();
        }
        try {
            var stored = JSON.readValue(content, StoredProject.class);
            if (stored == null || stored.version() != VERSION || stored.items().stream().anyMatch(Objects::isNull)) {
                throw new InvalidProjectException();
            }
            return new Project(stored.items().stream().map(StoredItem::toItem).toList());
        } catch (IOException | IllegalArgumentException invalid) {
            throw new InvalidProjectException();
        }
    }

    public void save(String name, Project project, boolean replace) throws IOException {
        var path = projectPath(name);
        Files.createDirectories(directory);
        if (replace && Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The project cannot be replaced");
        }
        var stored = new StoredProject(VERSION, project.items().stream().map(StoredItem::from).toList());
        var content = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(stored);
        if (content.length > MAX_BYTES) {
            throw new InvalidProjectException();
        }
        write(path, replace, output -> output.write(content));
    }

    public void delete(String name) throws IOException {
        var path = projectPath(name);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new InvalidProjectException();
        }
        Files.delete(path);
    }

    private Path projectPath(String name) {
        return directory.resolve(PREFIX + normalizeName(name) + SUFFIX);
    }

    /** Stage data in the same directory, so an interrupted write keeps the previous file intact. */
    static void write(Path destination, boolean replace, WriteContent content) throws IOException {
        var path = destination.toAbsolutePath();
        var temp = Files.createTempFile(path.getParent(), ".rvl-story-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temp)) {
                content.writeTo(output);
            }
            if (replace) {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                publishNew(temp, path);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void publishNew(Path temp, Path path) throws IOException {
        try {
            // Publish the complete file only if the name is still free, in one filesystem operation.
            Files.createLink(path, temp);
        } catch (FileAlreadyExistsException taken) {
            throw taken;
        } catch (UnsupportedOperationException | FileSystemException noLinks) {
            throw new ProjectPublicationException(noLinks);
        }
    }

    public static final class ProjectPublicationException extends IOException {
        private ProjectPublicationException(Exception cause) {
            super("Could not save atomically. Check folder permissions and hard-link support.", cause);
        }
    }

    @FunctionalInterface
    interface WriteContent {
        void writeTo(OutputStream output) throws IOException;
    }

    record StoredProject(int version, List<StoredItem> items) {}

    record StoredItem(String kind, long id, long parentId, long speakerId, String text) {
        static StoredItem from(Item item) {
            return new StoredItem(item.kind().name(), item.id(), item.parentId(), item.speakerId(), item.text());
        }

        Item toItem() {
            var itemKind = Kind.valueOf(kind);
            if (itemKind != Kind.DIALOGUE && speakerId != 0
                    || (itemKind == Kind.CHARACTER || itemKind == Kind.SCENE) && parentId != 0) {
                throw new IllegalArgumentException("Invalid story reference");
            }
            return switch (itemKind) {
                case CHARACTER -> new Storyboard.Character(id, text);
                case SCENE -> new Storyboard.Scene(id, text);
                case PANEL -> new Storyboard.Panel(id, parentId, text);
                case DIALOGUE -> new Storyboard.Dialogue(id, parentId, speakerId, text);
            };
        }
    }

    public static final class InvalidProjectException extends IOException {
        private InvalidProjectException() {
            super("The saved story project is missing, unreadable, or invalid.");
        }
    }
}
