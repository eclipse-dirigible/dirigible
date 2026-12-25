/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.intent.model.GeneratesIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.PostingIntent;

/**
 * The texts a posting or a create-from writes into a record (#9697): a {@code map:} value of a
 * posting and a cell of a create-from's computed item line that interpolates
 * {@code {sourceProperty}} tokens. Such a text is a catalog message, not a sentence compiled from
 * pieces: the model catalog carries the authored text as its default-language value, under
 * {@code postings.<posting>.<field>} and {@code generates.<generate>.lines.<line>.<field>}, and the
 * generated code resolves it in the application's language with the tokens as named parameters - so
 * a translation may move them. A copy, a literal and an expression are not texts and get no key.
 */
public final class WrittenTexts {

    /** The model catalog section of a posting's texts. */
    public static final String POSTINGS = "postings";

    /** The model catalog section of a create-from's texts. */
    public static final String GENERATES = "generates";

    /** A create-from's computed item lines, under its name in {@link #GENERATES}. */
    static final String LINES = "lines";

    private static final Pattern TOKEN = Pattern.compile("\\{(\\w+)\\}");

    private WrittenTexts() {}

    /**
     * Whether a mapped value is a text: it interpolates at least one {@code {token}}.
     *
     * @param value the value as authored
     * @return whether it is a text
     */
    public static boolean isText(String value) {
        return value != null && TOKEN.matcher(value)
                                     .find();
    }

    /**
     * The tokens a text interpolates, in order, each once.
     *
     * @param text the text
     * @return the token names as authored
     */
    static List<String> tokens(String text) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = TOKEN.matcher(text);
        while (matcher.find()) {
            if (!tokens.contains(matcher.group(1))) {
                tokens.add(matcher.group(1));
            }
        }
        return tokens;
    }

    /**
     * The catalog path of a posting's mapped text.
     *
     * @param posting the posting whose {@code map:} authors the text
     * @param field the mapped field as authored
     * @return the path, without the catalog itself
     */
    static String postingPath(String posting, String field) {
        return POSTINGS + "." + posting + "." + field;
    }

    /**
     * The catalog path of a create-from's computed item line cell.
     *
     * @param generate the create-from
     * @param line the line's number, from 1
     * @param field the cell's field as authored
     * @return the path, without the catalog itself
     */
    static String linePath(String generate, int line, String field) {
        return GENERATES + "." + generate + "." + LINES + "." + line + "." + field;
    }

    /**
     * Every text of the model's postings and create-froms, nested as the catalog holds them.
     *
     * @param model the model
     * @param generates every create-from the model declares, its {@code createItems:} included
     * @return the sections, empty when the model writes no text
     */
    public static Map<String, Object> of(IntentModel model, List<GeneratesIntent> generates) {
        Map<String, Object> sections = new LinkedHashMap<>();
        Map<String, Object> postings = new LinkedHashMap<>();
        for (PostingIntent posting : model.getPostings()) {
            Map<String, Object> texts = new LinkedHashMap<>();
            if (posting.getName() != null && posting.getMap() != null) {
                posting.getMap()
                       .forEach((field, value) -> {
                           if (isText(value)) {
                               texts.put(field, value.trim());
                           }
                       });
            }
            if (!texts.isEmpty()) {
                postings.put(posting.getName(), texts);
            }
        }
        if (!postings.isEmpty()) {
            sections.put(POSTINGS, postings);
        }
        Map<String, Object> creates = new LinkedHashMap<>();
        for (GeneratesIntent generate : generates) {
            Map<String, Object> lines = new LinkedHashMap<>();
            List<Map<String, String>> rows = generate.getItemLines();
            for (int i = 0; generate.getName() != null && rows != null && i < rows.size(); i++) {
                Map<String, Object> cells = new LinkedHashMap<>();
                rows.get(i)
                    .forEach((field, value) -> {
                        if (!"when".equalsIgnoreCase(field) && isText(value)) {
                            cells.put(field, value.trim());
                        }
                    });
                if (!cells.isEmpty()) {
                    lines.put(String.valueOf(i + 1), cells);
                }
            }
            if (!lines.isEmpty()) {
                creates.put(generate.getName(), Map.of(LINES, lines));
            }
        }
        if (!creates.isEmpty()) {
            sections.put(GENERATES, creates);
        }
        return sections;
    }
}
