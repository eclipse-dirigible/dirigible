/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Splits a page file into markup, interpolations and control tags.
 *
 * <p>
 * It works on the text, never on parsed HTML: whatever is not a tag or an interpolation reaches the
 * browser exactly as the author wrote it. The one thing it removes is a line that holds nothing but
 * control tags and whitespace - such a line goes with its line break, so a loop does not leave an
 * empty line per item behind.
 *
 * <p>
 * A tag ends at the first comment end outside a quoted string, and an interpolation at its closing
 * braces outside a quoted string and outside a nested pair of braces, so an expression may carry
 * both: a string holding an arrow, a map written inline.
 */
final class TemplateLexer {

    private static final String TAG_OPEN = "<!--ssr:";

    private static final String TAG_CLOSE = "-->";

    private static final String PRINT_OPEN = "{{";

    private static final String RAW_OPEN = "{{{";

    private static final String RAW_END = "<!--ssr:end-->";

    private static final String KEYWORD_RAW = "raw";

    private static final String KEYWORD_NOTE = "note";

    private static final int NONE = -1;

    private enum Kind {
        TEXT, PRINT, CONTROL
    }

    /**
     * A stretch of the source. A control tag that emits nothing - a note, the delimiters of a raw block
     * - has no token.
     */
    private record Piece(Kind kind, int start, int end, Token token) {
    }

    private final String path;

    private final String source;

    private final int[] lineStarts;

    private final List<Piece> pieces = new ArrayList<>();

    private TemplateLexer(String path, String source) {
        this.path = path;
        this.source = source;
        this.lineStarts = lineStartsOf(source);
    }

    /**
     * Splits a page file.
     *
     * @param path the registry path of the file, for error messages
     * @param source the content of the file
     * @return its tokens, in order; adjacent markup is one token
     * @throws PageTemplateException when a tag or an interpolation is not closed
     */
    static List<Token> tokenize(String path, String source) {
        TemplateLexer lexer = new TemplateLexer(path, source);
        lexer.scan();
        return lexer.tokens();
    }

    private void scan() {
        int length = source.length();
        int position = 0;
        int tag = source.indexOf(TAG_OPEN);
        int print = source.indexOf(PRINT_OPEN);
        while (position < length) {
            if (tag != NONE && tag < position) {
                tag = source.indexOf(TAG_OPEN, position);
            }
            if (print != NONE && print < position) {
                print = source.indexOf(PRINT_OPEN, position);
            }
            if (tag == NONE && print == NONE) {
                addText(position, length);
                return;
            }
            boolean tagFirst = print == NONE || (tag != NONE && tag < print);
            int next = tagFirst ? tag : print;
            addText(position, next);
            position = tagFirst ? scanTag(next) : scanPrint(next);
        }
    }

    private void addText(int start, int end) {
        if (end > start) {
            pieces.add(new Piece(Kind.TEXT, start, end, null));
        }
    }

    /**
     * Reads the tag starting at an offset.
     *
     * @return the offset after the tag - after the whole block, for a raw one
     */
    private int scanTag(int start) {
        int line = lineOf(start);
        int keywordStart = start + TAG_OPEN.length();
        int keywordEnd = keywordStart;
        while (keywordEnd < source.length() && Character.isLetter(source.charAt(keywordEnd))) {
            keywordEnd++;
        }
        String keyword = source.substring(keywordStart, keywordEnd);
        if (keyword.isEmpty()) {
            throw error(line, "a tag needs a keyword after [" + TAG_OPEN + "]");
        }
        // A note is free text, quotes and all, so only its comment end closes it.
        int close = KEYWORD_NOTE.equals(keyword) ? source.indexOf(TAG_CLOSE, keywordEnd) : closeOfTag(keywordEnd);
        if (close == NONE) {
            throw error(line, "the [" + TAG_OPEN + keyword + "] tag is not closed");
        }
        int end = close + TAG_CLOSE.length();
        if (KEYWORD_NOTE.equals(keyword)) {
            pieces.add(new Piece(Kind.CONTROL, start, end, null));
            return end;
        }
        String arguments = source.substring(keywordEnd, close)
                                 .strip();
        if (KEYWORD_RAW.equals(keyword)) {
            return scanRaw(start, end, arguments, line);
        }
        pieces.add(new Piece(Kind.CONTROL, start, end, new Token.Tag(keyword, arguments, line)));
        return end;
    }

    private int scanRaw(int start, int end, String arguments, int line) {
        if (!arguments.isEmpty()) {
            throw error(line, "the raw tag takes no arguments");
        }
        int rawEnd = source.indexOf(RAW_END, end);
        if (rawEnd == NONE) {
            throw error(line, "the raw block is not closed with [" + RAW_END + "]");
        }
        pieces.add(new Piece(Kind.CONTROL, start, end, null));
        addText(end, rawEnd);
        int after = rawEnd + RAW_END.length();
        pieces.add(new Piece(Kind.CONTROL, rawEnd, after, null));
        return after;
    }

    /** The offset of the comment end that closes a tag, skipping quoted strings. */
    private int closeOfTag(int from) {
        int index = from;
        while (index < source.length()) {
            char current = source.charAt(index);
            if (isQuote(current)) {
                index = afterString(index);
                if (index == NONE) {
                    return NONE;
                }
            } else if (source.startsWith(TAG_CLOSE, index)) {
                return index;
            } else {
                index++;
            }
        }
        return NONE;
    }

    /**
     * Reads the interpolation starting at an offset.
     *
     * @return the offset after its closing braces
     */
    private int scanPrint(int start) {
        int line = lineOf(start);
        boolean raw = source.startsWith(RAW_OPEN, start);
        String close = raw ? "}}}" : "}}";
        int expressionStart = start + close.length();
        int depth = 0;
        int index = expressionStart;
        while (index < source.length()) {
            char current = source.charAt(index);
            if (isQuote(current)) {
                index = afterString(index);
                if (index == NONE) {
                    break;
                }
            } else if (current == '{') {
                depth++;
                index++;
            } else if (current == '}' && depth > 0) {
                depth--;
                index++;
            } else if (current == '}') {
                if (!source.startsWith(close, index)) {
                    throw error(line, "the interpolation is not closed with [" + close + "]"
                            + (raw ? "; write a space after [{{] when the expression itself starts with a brace" : ""));
                }
                String expression = source.substring(expressionStart, index)
                                          .strip();
                if (expression.isEmpty()) {
                    throw error(line, "the interpolation is empty");
                }
                int end = index + close.length();
                pieces.add(new Piece(Kind.PRINT, start, end, new Token.Print(expression, raw, line)));
                return end;
            } else {
                index++;
            }
        }
        throw error(line, "the interpolation is not closed with [" + close + "]");
    }

    private static boolean isQuote(char character) {
        return character == '\'' || character == '"';
    }

    /**
     * The offset after the quoted string starting at an offset. A quote is written twice inside a
     * string, which reads here as one string ending and the next starting - the same result.
     */
    private int afterString(int start) {
        int close = source.indexOf(source.charAt(start), start + 1);
        return close == NONE ? NONE : close + 1;
    }

    private List<Token> tokens() {
        boolean[] standalone = standaloneLines();
        List<Token> tokens = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (Piece piece : pieces) {
            if (piece.kind() == Kind.TEXT) {
                appendKept(text, piece, standalone);
            } else if (piece.token() != null) {
                flush(text, tokens);
                tokens.add(piece.token());
            }
        }
        flush(text, tokens);
        return tokens;
    }

    private static void flush(StringBuilder text, List<Token> tokens) {
        if (!text.isEmpty()) {
            tokens.add(new Token.Text(text.toString()));
            text.setLength(0);
        }
    }

    /** Appends the markup of a piece, without what lies on a line that is removed. */
    private void appendKept(StringBuilder text, Piece piece, boolean[] standalone) {
        int line = lineIndexOf(piece.start());
        int position = piece.start();
        while (position < piece.end()) {
            int end = Math.min(lineEnd(line), piece.end());
            if (!standalone[line]) {
                text.append(source, position, end);
            }
            position = end;
            line++;
        }
    }

    /**
     * The lines that hold nothing but control tags and whitespace. A tag spanning several lines is not
     * one of them, and neither is a line with an interpolation.
     */
    private boolean[] standaloneLines() {
        boolean[] standalone = new boolean[lineStarts.length];
        int first = 0;
        for (int line = 0; line < lineStarts.length; line++) {
            int start = lineStarts[line];
            int end = lineEnd(line);
            while (first < pieces.size() && pieces.get(first)
                                                  .end() <= start) {
                first++;
            }
            boolean control = false;
            boolean eligible = true;
            for (int index = first; eligible && index < pieces.size() && pieces.get(index)
                                                                               .start() < end; index++) {
                Piece piece = pieces.get(index);
                if (piece.kind() == Kind.TEXT) {
                    eligible = isBlank(Math.max(piece.start(), start), Math.min(piece.end(), end));
                } else if (piece.kind() == Kind.CONTROL && piece.start() >= start && piece.end() <= end) {
                    control = true;
                } else {
                    eligible = false;
                }
            }
            standalone[line] = eligible && control;
        }
        return standalone;
    }

    private boolean isBlank(int start, int end) {
        for (int index = start; index < end; index++) {
            if (!Character.isWhitespace(source.charAt(index))) {
                return false;
            }
        }
        return true;
    }

    private static int[] lineStartsOf(String source) {
        int[] starts = new int[16];
        int count = 1;
        for (int index = source.indexOf('\n'); index != NONE; index = source.indexOf('\n', index + 1)) {
            if (count == starts.length) {
                starts = Arrays.copyOf(starts, count * 2);
            }
            starts[count++] = index + 1;
        }
        return Arrays.copyOf(starts, count);
    }

    private int lineEnd(int line) {
        return line + 1 < lineStarts.length ? lineStarts[line + 1] : source.length();
    }

    private int lineIndexOf(int offset) {
        int found = Arrays.binarySearch(lineStarts, offset);
        return found >= 0 ? found : -found - 2;
    }

    private int lineOf(int offset) {
        return lineIndexOf(offset) + 1;
    }

    private PageTemplateException error(int line, String detail) {
        return new PageTemplateException(path, line, detail, null);
    }
}
