/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.document;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.eclipse.dirigible.parsers.document.renderer.ImageResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Where the text of a word wider than its column lands on the page (#9625), read back from the
 * rendered PDF: the positions of the drawn glyphs, not the stylesheet they came from.
 */
class PrintLongWordTest {

    /** The page is 595pt wide with margins of 40pt. */
    private static final double LEFT = 40;
    private static final double RIGHT = 555;

    /** A position is read back rounded to the font's thousandth of an em. */
    private static final double ROUNDING = 0.1;

    private static final String INVOICE = """
            <document>
                <page>
                    <table source="items">
                        <column width="3*" label="Name">{{Name}}</column>
                        <column width="*" align="right" label="Quantity">{{Quantity}}</column>
                        <column width="*" align="right" label="Total">{{Total}}</column>
                    </table>
                </page>
            </document>
            """;

    /** The right edge of the {@code 3*} column. */
    private static final double NAME_RIGHT = LEFT + (RIGHT - LEFT) * 3 / 5;

    @ParameterizedTest
    @ValueSource(strings = {"SteelBoltM8x40Zinc", "СтоманенБолтШЩЖМ8х40"})
    void aLongWordStaysInItsColumnAndTheFiguresInTheirs(String part) throws IOException {
        String name = part.repeat(12)
                          .substring(0, 200);
        List<Glyph> glyphs = print(INVOICE, Map.of("items", List.of(Map.of("Name", name, "Quantity", "12", "Total", "1 254.00"),
                Map.of("Name", "Short", "Quantity", "3", "Total", "7.00"))));

        List<Glyph> cell = glyphs.stream()
                                 .filter(glyph -> glyph.left() < NAME_RIGHT)
                                 .toList();
        String column = textOf(cell);
        assertEquals("Name" + name + "Short", column, "the whole value is drawn, and nothing beside it");
        assertTrue(cell.stream()
                       .allMatch(glyph -> glyph.right() <= NAME_RIGHT - 2 + ROUNDING),
                "nothing runs over the padding of the column");

        List<Double> lines = linesOf(cell);
        assertTrue(lines.size() > 5, "the name is on several lines, was " + lines);
        double firstLine = lines.get(1);
        double nextRow = lines.get(lines.size() - 1);
        assertEquals("121254.00", textOf(onLine(glyphs, firstLine).filter(glyph -> glyph.left() > NAME_RIGHT)
                                                                  .toList()),
                "the figures stay whole on the first line of their row");
        assertEquals("Short37.00", textOf(onLine(glyphs, nextRow).toList()), "the row grew, the next one starts below it");
        assertTrue(glyphs.stream()
                         .allMatch(glyph -> glyph.right() <= RIGHT),
                "nothing leaves the page");
        assertTrue(glyphs.stream()
                         .allMatch(glyph -> glyph.fontSize() == 10),
                "the long name does not shrink the table");
    }

    @Test
    void theTextCopiedOutOfThePdfIsTheValue() throws IOException {
        String code = "ART4711XK".repeat(20);
        byte[] pdf = PrintRenderer.renderPdf(INVOICE, "en", Map.of("items", List.of(Map.of("Name", code, "Total", "7.00"))),
                ImageResolver.PASS_THROUGH);

        try (PDDocument document = Loader.loadPDF(pdf)) {
            String text = new PDFTextStripper().getText(document);
            assertFalse(text.contains("\u200B"), "no break opportunity is left in the text");
            assertTrue(text.replaceAll("\\R", "")
                           .contains(code),
                    text);
        }
    }

    @Test
    void aLongWordInARowStaysInItsCell() throws IOException {
        String value = "Непрекъснато".repeat(10);
        List<Glyph> glyphs = print("""
                <document>
                    <page>
                        <row>
                            <stack width="200">
                                <field label="Code">{{document.Value}}</field>
                                <text style="caption">{{document.Value}}</text>
                            </stack>
                            <text>{{document.Value}}</text>
                        </row>
                    </page>
                </document>
                """, Map.of("document", Map.of("Value", value)));

        double middle = LEFT + 200;
        assertEquals("Code:" + value + value, textOf(glyphs.stream()
                                                           .filter(glyph -> glyph.left() < middle - ROUNDING)
                                                           .toList()));
        assertTrue(glyphs.stream()
                         .allMatch(glyph -> glyph.left() >= middle - ROUNDING || glyph.right() <= middle + ROUNDING),
                "the left cell ends at its edge");
        assertTrue(glyphs.stream()
                         .allMatch(glyph -> glyph.right() <= RIGHT + ROUNDING),
                "the right cell ends at the margin");
    }

    /**
     * The widths the parser library lists are those of the embedded font, in both faces: for every
     * letter a word that just fits its cell stays whole on a line of its own, and one a letter longer
     * breaks inside the cell.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void everyLetterIsMeasuredAsItIsDrawn(boolean bold) throws IOException {
        double width = 150;
        String style = bold ? " style=\"caption\"" : "";
        double fontSize = bold ? 9 : 10;
        String letters = letters();
        String single = "<document><page>%s</page></document>".formatted(letters.chars()
                                                                                .mapToObj(c -> "<text" + style + ">" + (char) c + "</text>")
                                                                                .collect(Collectors.joining()));
        Map<String, Double> drawn = new HashMap<>();
        for (Glyph glyph : print(single, Map.of())) {
            drawn.put(glyph.text(), glyph.right() - glyph.left());
        }

        List<String> misjudged = new ArrayList<>();
        StringBuilder rows = new StringBuilder();
        for (char letter : letters.toCharArray()) {
            Double advance = drawn.get(String.valueOf(letter));
            if (advance == null) {
                misjudged.add(letter + " is not drawn");
                continue;
            }
            int fits = (int) Math.floor((width - 0.5) / advance);
            rows.append(row(style, letter, fits))
                .append(row(style, letter, (int) Math.floor((width + 0.5) / advance) + 1));
        }
        assertEquals(List.of(), misjudged);

        String fo = PrintRenderer.renderFo("<document><page>" + rows + "</page></document>", "en", Map.of(), ImageResolver.PASS_THROUGH);
        List<String> words = fo.lines()
                               .filter(line -> line.contains(">x "))
                               .map(line -> line.substring(line.indexOf(">x ") + 3, line.indexOf("</fo:block>")))
                               .toList();
        assertEquals(letters.length() * 2, words.size());
        for (int i = 0; i < words.size(); i++) {
            boolean broken = words.get(i)
                                  .contains("\u200B");
            if (broken != (i % 2 == 1)) {
                misjudged.add(words.get(i)
                                   .charAt(0)
                        + (broken ? " breaks a word that fits" : " lets a word overflow") + " at " + fontSize + "pt");
            }
        }
        assertEquals(List.of(), misjudged);
    }

    private static String row(String style, char letter, int count) {
        return "<row><text width=\"150\"" + style + ">x " + String.valueOf(letter)
                                                                  .repeat(count)
                + "</text><text>y</text></row>";
    }

    /** The letters of the Latin, Greek and Cyrillic alphabets a business document is written in. */
    private static String letters() {
        StringBuilder letters = new StringBuilder();
        for (int[] range : new int[][] {{'A', 'Z'}, {'a', 'z'}, {0xC0, 0x17F}, {0x386, 0x3CE}, {0x400, 0x45F}}) {
            for (int c = range[0]; c <= range[1]; c++) {
                if (Character.isLetter(c)) {
                    letters.append((char) c);
                }
            }
        }
        return letters.toString();
    }

    /** One drawn character: where it starts and ends across the page, its baseline and size. */
    private record Glyph(String text, double left, double right, double baseline, double fontSize) {
    }

    /** The drawn characters but the spaces, in the order of the page's content. */
    private static List<Glyph> print(String template, Map<String, Object> data) throws IOException {
        byte[] pdf = PrintRenderer.renderPdf(template, "bg", data, ImageResolver.PASS_THROUGH);
        List<Glyph> glyphs = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(pdf)) {
            new PDFTextStripper() {
                @Override
                protected void processTextPosition(TextPosition text) {
                    if (!text.getUnicode()
                             .isBlank()) {
                        glyphs.add(new Glyph(text.getUnicode(), text.getXDirAdj(), text.getXDirAdj() + text.getWidthDirAdj(),
                                text.getYDirAdj(), Math.round(text.getFontSizeInPt() * 10) / 10.0));
                    }
                }
            }.getText(document);
        }
        return glyphs;
    }

    private static List<Double> linesOf(List<Glyph> glyphs) {
        return glyphs.stream()
                     .map(Glyph::baseline)
                     .distinct()
                     .sorted()
                     .toList();
    }

    private static Stream<Glyph> onLine(List<Glyph> glyphs, double baseline) {
        return glyphs.stream()
                     .filter(glyph -> glyph.baseline() == baseline);
    }

    private static String textOf(List<Glyph> glyphs) {
        return glyphs.stream()
                     .map(Glyph::text)
                     .collect(Collectors.joining());
    }
}
