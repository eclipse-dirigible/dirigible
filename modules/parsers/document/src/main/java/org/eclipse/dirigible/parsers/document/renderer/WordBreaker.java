/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.parsers.document.renderer;

import java.text.BreakIterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lets a word wider than the space it is printed in break inside it (#9625). FOP ends a line only
 * at a break opportunity, so such a word runs over its neighbours and off the page; a zero-width
 * space (U+200B) put into it is one. FOP takes it as the opportunity only and draws no glyph for
 * it, so the text copied out of the PDF is the value as it was entered.
 *
 * <p>
 * Everything that fits stays exactly as it is. A word that does not may break after a hyphen, a
 * dash, a slash or another separator, and between any two characters of a part that is still too
 * wide by itself - never inside a character made of several code points. A text that is a figure as
 * a whole is never broken.
 */
final class WordBreaker {

    private static final char ZERO_WIDTH_SPACE = '\u200B';

    /** A space narrower than this many points holds no readable text, so nothing is broken into it. */
    private static final double NARROWEST = 10;

    /** A figure: digits with grouping spaces, separators, a sign or a percent - printed unbroken. */
    private static final Pattern FIGURE = Pattern.compile("[-+]?[\\s\\u00A0\\u202F.,]*+\\d[\\d\\s\\u00A0\\u202F.,]*+%?");

    private static final Pattern WORD = Pattern.compile("\\S+");

    /**
     * What a word may break after: FOP does so by itself after most of these, but for a digit that
     * follows.
     */
    private static final String SEPARATORS = "-\\u00AD\\u2010-\\u2014/_|?!\\u200B";

    /** A part of a word up to and including the separators it may break after. */
    private static final Pattern PART = Pattern.compile("[^" + SEPARATORS + "]*+[" + SEPARATORS + "]++|[^" + SEPARATORS + "]++");

    private WordBreaker() {}

    /**
     * Whether a text is a figure as a whole.
     *
     * @param text the text
     * @return whether it has to stay on one line
     */
    static boolean isFigure(String text) {
        return FIGURE.matcher(text.strip())
                     .matches();
    }

    /**
     * Whether a word is wider than the space it is printed in, and so is broken.
     *
     * @param word the word
     * @param width the space, in points
     * @param fontSize the font size, in points
     * @param bold whether it is set in the bold face
     * @return whether it does not fit one line
     */
    static boolean isTooWide(String word, double width, double fontSize, boolean bold) {
        return width >= NARROWEST && DejaVuSansWidths.ems(word, bold) * fontSize > width;
    }

    /**
     * What of a word stays on one line where it is printed: the word itself when it fits, else those of
     * its parts between the separators that do. A part that does not is broken anywhere.
     *
     * @param word the word
     * @param width the space, in points
     * @param fontSize the font size, in points
     * @return the unbroken parts, none when the whole word is broken
     */
    static List<String> unbroken(String word, double width, double fontSize) {
        if (!isTooWide(word, width, fontSize, false)) {
            return List.of(word);
        }
        return PART.matcher(word)
                   .results()
                   .map(MatchResult::group)
                   .filter(part -> !isTooWide(part, width, fontSize, false))
                   .toList();
    }

    /**
     * The text with break opportunities in the words that do not fit the space it is printed in.
     *
     * @param text the text
     * @param width the space, in points
     * @param fontSize the font size, in points
     * @param bold whether it is set in the bold face
     * @return the text, the same one when every word fits or when it is a figure
     */
    static String breakable(String text, double width, double fontSize, boolean bold) {
        if (isFigure(text)) {
            return text;
        }
        return WORD.matcher(text)
                   .replaceAll(word -> Matcher.quoteReplacement(
                           isTooWide(word.group(), width, fontSize, bold) ? breakWord(word.group(), width, fontSize, bold) : word.group()));
    }

    private static String breakWord(String word, double width, double fontSize, boolean bold) {
        StringBuilder broken = new StringBuilder(word.length() * 2);
        Matcher part = PART.matcher(word);
        while (part.find()) {
            if (!broken.isEmpty()) {
                broken.append(ZERO_WIDTH_SPACE);
            }
            if (isTooWide(part.group(), width, fontSize, bold)) {
                appendCharacters(broken, part.group());
            } else {
                broken.append(part.group());
            }
        }
        return broken.toString();
    }

    private static void appendCharacters(StringBuilder broken, String part) {
        BreakIterator characters = BreakIterator.getCharacterInstance(Locale.ROOT);
        characters.setText(part);
        int start = characters.first();
        for (int end = characters.next(); end != BreakIterator.DONE; start = end, end = characters.next()) {
            if (start > 0) {
                broken.append(ZERO_WIDTH_SPACE);
            }
            broken.append(part, start, end);
        }
    }
}
