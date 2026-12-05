package io.github.stevdrey.realtimevoicelab.story;

import java.awt.Color;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.github.stevdrey.realtimevoicelab.realtime.Storyboard;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComicPdfExporterTest {
    @TempDir Path directory;

    @Test
    void rendersPrintableBoxesAndPaginatesLongDialogueWithoutImages() throws IOException {
        var items = new ArrayList<Storyboard.Item>(List.of(new Storyboard.Character(1, "Zorro de papel"),
                new Storyboard.Scene(2, "Jardín lunar"), new Storyboard.Panel(3, 2, "La luna enciende el farol"),
                new Storyboard.Scene(4, "Crystal cave")));
        for (int i = 5; i < 28; i++) {
            items.add(new Storyboard.Dialogue(i, 3, 1, "¡Brilla, estrella! ".repeat(24) + i));
        }
        var pdf = directory.resolve("comic.pdf");
        new ComicPdfExporter().export(new Storyboard.Project(items), pdf);

        try (var document = Loader.loadPDF(pdf.toFile())) {
            assertTrue(document.getNumberOfPages() >= 3);
            var renderer = new PDFRenderer(document);
            int boxes = 0;
            for (int pageIndex = 0; pageIndex < document.getNumberOfPages(); pageIndex++) {
                var page = document.getPage(pageIndex);
                assertEquals(612, page.getMediaBox().getWidth());
                assertEquals(792, page.getMediaBox().getHeight());
                assertFalse(page.getResources().getXObjectNames().iterator().hasNext());
                var image = renderer.renderImage(pageIndex);
                var tokens = new PDFStreamParser(page).parse();
                for (int i = 4; i < tokens.size(); i++) {
                    if (tokens.get(i) instanceof Operator operator && operator.getName().equals("re")) {
                        int x = ((COSNumber) tokens.get(i - 4)).intValue();
                        int y = ((COSNumber) tokens.get(i - 3)).intValue();
                        int width = ((COSNumber) tokens.get(i - 2)).intValue();
                        int height = ((COSNumber) tokens.get(i - 1)).intValue();
                        assertTrue(x >= 40 && x + width <= 572 && y >= 40 && y + height <= 752);
                        assertEquals(Color.WHITE.getRGB(), image.getRGB(x + width / 2, y + height / 2));
                        assertTrue(image.getRGB(x + width / 2, y) != Color.WHITE.getRGB());
                        boxes++;
                    }
                }
            }
            assertEquals(2, boxes, "One box per panel, including a blank panel for the scene without panels");
        }
    }

    @Test
    void preservesExistingFilesIfExportCannotStartOrCommit() throws IOException {
        var pdf = Files.writeString(directory.resolve("comic.pdf"), "original file");
        var noScene = new Storyboard.Project(List.of(new Storyboard.Character(1, "Paper fox")));
        var exporter = new ComicPdfExporter();
        assertThrows(IllegalArgumentException.class, () -> exporter.export(noScene, pdf));
        assertEquals("original file", Files.readString(pdf));

        var blocked = Files.createDirectory(directory.resolve("blocked.pdf"));
        var valid = new Storyboard.Project(List.of(new Storyboard.Scene(1, "Moon garden")));
        assertThrows(IOException.class, () -> exporter.export(valid, blocked));
        assertTrue(Files.isDirectory(blocked));
        try (var entries = Files.list(directory)) {
            assertEquals(List.of("blocked.pdf", "comic.pdf"),
                    entries.map(path -> path.getFileName().toString()).sorted().toList());
        }
    }
}
