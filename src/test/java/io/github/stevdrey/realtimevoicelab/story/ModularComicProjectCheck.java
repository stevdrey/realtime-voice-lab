package io.github.stevdrey.realtimevoicelab.story;

import java.nio.file.Files;

import io.github.stevdrey.realtimevoicelab.realtime.Storyboard;
import org.apache.pdfbox.Loader;

/** Exercises the installed application's module boundaries, which classpath tests cannot check. */
public final class ModularComicProjectCheck {
    private ModularComicProjectCheck() {}

    public static void main(String[] args) throws Exception {
        var directory = Files.createTempDirectory("rvl-comic-module-");
        var saved = directory.resolve("story-moon garden.json");
        var pdf = directory.resolve("comic.pdf");
        try {
            Files.writeString(saved, """
                    {"version":1,"items":[
                      {"kind":"CHARACTER","id":1,"parentId":0,"speakerId":0,"text":"Paper fox"},
                      {"kind":"SCENE","id":2,"parentId":0,"speakerId":0,"text":"Moon garden"},
                      {"kind":"PANEL","id":3,"parentId":2,"speakerId":0,"text":"A lantern shines"},
                      {"kind":"DIALOGUE","id":4,"parentId":3,"speakerId":1,"text":"Hello!"}
                    ]}
                    """);
            var project = new StoryProjectStore(directory).load("Moon Garden");
            if (project.items().size() != 4
                    || !project.items().getLast().equals(new Storyboard.Dialogue(4, 3, 1, "Hello!"))) {
                throw new AssertionError("The module must restore the saved storyboard and speakers");
            }
            new ComicPdfExporter().export(project, pdf);
            try (var document = Loader.loadPDF(pdf.toFile())) {
                if (document.getNumberOfPages() != 1) {
                    throw new AssertionError("The exported comic must have one readable page");
                }
            }
        } finally {
            Files.deleteIfExists(pdf);
            Files.deleteIfExists(saved);
            Files.delete(directory);
        }
    }
}
