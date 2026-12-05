package io.github.stevdrey.realtimevoicelab.story;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.PathIterator;
import java.io.IOException;
import java.nio.file.Path;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import io.github.stevdrey.realtimevoicelab.realtime.Storyboard;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Item;
import io.github.stevdrey.realtimevoicelab.realtime.Storyboard.Project;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.util.Matrix;

/** Formats story text and blank drawing boxes as a black-and-white, US Letter PDF. */
public final class ComicPdfExporter {
    private static final float MARGIN = 42;
    private static final float WIDTH = PDRectangle.LETTER.getWidth() - 2 * MARGIN;
    private static final float BOTTOM = PDRectangle.LETTER.getHeight() - MARGIN;
    private static final float BOX_HEIGHT = 140;
    private static final float LINE_HEIGHT = 16;
    private static final Font TITLE = new Font(Font.SANS_SERIF, Font.BOLD, 21);
    private static final Font HEADING = new Font(Font.SANS_SERIF, Font.BOLD, 12);
    private static final Font BODY = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
    private static final FontRenderContext METRICS = new FontRenderContext(null, true, true);

    public void export(Project project, Path destination) throws IOException {
        if (!project.hasScenes()) {
            throw new IllegalArgumentException("Add a scene before exporting");
        }
        var characters = new HashMap<Long, String>();
        var children = new HashMap<Long, List<Item>>();
        var scenes = new ArrayList<Storyboard.Scene>();
        for (var item : project.items()) {
            switch (item) {
                case Storyboard.Character character -> characters.put(character.id(), character.text());
                case Storyboard.Scene scene -> scenes.add(scene);
                case Storyboard.Panel panel -> children.computeIfAbsent(panel.parentId(), id -> new ArrayList<>()).add(panel);
                case Storyboard.Dialogue line -> children.computeIfAbsent(line.parentId(), id -> new ArrayList<>()).add(line);
            }
        }
        try (var document = new PDDocument()) {
            document.getDocumentInformation().setTitle("Comic storyboard");
            try (var pages = new Pages(document)) {
                pages.newPage();
                int sceneNumber = 0;
                for (var scene : scenes) {
                    String heading = "Scene " + ++sceneNumber;
                    var panels = children.getOrDefault(scene.id(), List.of());
                    if (panels.isEmpty()) {
                        pages.panel(heading + " / Panel 1", "Setting: " + scene.text(), "", List.of());
                    }
                    for (int i = 0; i < panels.size(); i++) {
                        var panel = panels.get(i);
                        var dialogue = children.getOrDefault(panel.id(), List.of()).stream()
                                .map(line -> characters.get(line.speakerId()) + ": " + line.text()).toList();
                        pages.panel(heading + " / Panel " + (i + 1), i == 0 ? "Setting: " + scene.text() : "",
                                "Action: " + panel.text(), dialogue);
                    }
                }
            }
            StoryProjectStore.write(destination, true, document::save);
        }
    }

    private static final class Pages implements AutoCloseable {
        private final PDDocument document;
        private PDPageContentStream content;
        private float y;

        Pages(PDDocument document) {
            this.document = document;
        }

        void panel(String heading, String setting, String action, List<String> dialogue) throws IOException {
            var description = new ArrayList<>(wrap(setting));
            description.addAll(wrap(action));
            if (y + LINE_HEIGHT * (1 + description.size()) + BOX_HEIGHT + 8 > BOTTOM) {
                newPage();
            }
            line(new TextLayout(heading, HEADING, METRICS));
            for (var detail : description) {
                line(detail);
            }
            y += 4;
            content.addRect(MARGIN, y, WIDTH, BOX_HEIGHT);
            content.stroke();
            y += BOX_HEIGHT + 8;
            for (var speech : dialogue) {
                for (var detail : wrap(speech)) {
                    if (y + LINE_HEIGHT > BOTTOM) {
                        newPage();
                        line(new TextLayout(heading + " continued", HEADING, METRICS));
                    }
                    line(detail);
                }
            }
            y += 16;
        }

        private List<TextLayout> wrap(String text) {
            var printable = text.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", " ").strip();
            if (printable.isEmpty()) {
                return List.of();
            }
            var attributed = new AttributedString(printable);
            attributed.addAttribute(TextAttribute.FONT, BODY);
            var measurer = new LineBreakMeasurer(attributed.getIterator(), METRICS);
            var lines = new ArrayList<TextLayout>();
            while (measurer.getPosition() < printable.length()) {
                lines.add(measurer.nextLayout(WIDTH));
            }
            return lines;
        }

        private void newPage() throws IOException {
            close();
            var page = new PDPage(PDRectangle.LETTER);
            document.addPage(page);
            content = new PDPageContentStream(document, page);
            content.transform(new Matrix(1, 0, 0, -1, 0, PDRectangle.LETTER.getHeight()));
            y = MARGIN + 6;
            var number = new TextLayout("Page " + document.getNumberOfPages(), BODY, METRICS);
            drawText(number, MARGIN + WIDTH - number.getAdvance());
            line(new TextLayout("Comic storyboard", TITLE, METRICS));
            y += 9;
            content.moveTo(MARGIN, y);
            content.lineTo(MARGIN + WIDTH, y);
            content.stroke();
            y += 14;
        }

        private void line(TextLayout text) throws IOException {
            drawText(text, MARGIN);
            y += LINE_HEIGHT;
        }

        private void drawText(TextLayout text, float x) throws IOException {
            // Use the desktop font fallback and embed glyph outlines for portable printing.
            var baseline = AffineTransform.getTranslateInstance(x, y + 11);
            var outline = text.getOutline(baseline).getPathIterator(null, 0.1);
            var coordinates = new float[6];
            for (; !outline.isDone(); outline.next()) {
                switch (outline.currentSegment(coordinates)) {
                    case PathIterator.SEG_MOVETO -> content.moveTo(coordinates[0], coordinates[1]);
                    case PathIterator.SEG_LINETO -> content.lineTo(coordinates[0], coordinates[1]);
                    case PathIterator.SEG_CLOSE -> content.closePath();
                    default -> throw new IllegalStateException("Expected a flattened glyph outline");
                }
            }
            content.fill();
        }

        @Override
        public void close() throws IOException {
            if (content != null) {
                var pageContent = content;
                content = null;
                pageContent.close();
            }
        }
    }
}
