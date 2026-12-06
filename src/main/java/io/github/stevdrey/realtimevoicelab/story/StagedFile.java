package io.github.stevdrey.realtimevoicelab.story;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Publish a complete file from a private staging file on the same filesystem. */
final class StagedFile {
    private StagedFile() {}

    static void write(Path destination, String prefix, boolean replace, Content content) throws IOException {
        var path = destination.toAbsolutePath();
        var staged = Files.createTempFile(path.getParent(), prefix, ".tmp");
        try {
            try (var output = Files.newOutputStream(staged)) {
                content.writeTo(output);
            }
            if (replace) {
                Files.move(staged, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                try {
                    Files.createLink(path, staged);
                } catch (FileAlreadyExistsException taken) {
                    throw taken;
                } catch (UnsupportedOperationException | FileSystemException noLinks) {
                    throw new PublicationException(noLinks);
                }
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    @FunctionalInterface
    interface Content {
        void writeTo(OutputStream output) throws IOException;
    }

    static final class PublicationException extends IOException {
        private PublicationException(Exception cause) {
            super(cause);
        }
    }
}
