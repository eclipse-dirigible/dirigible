/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.mail;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.base.i18n.CatalogMessages;
import org.eclipse.dirigible.sdk.db.CheckMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Renders the subject, body and marked-up alternative of a generated notify block (#9252): the
 * catalog text of the delivery language, else the authored one, with its conditional blocks decided
 * and its placeholders filled in.
 *
 * <p>
 * A {@code {#if <condition>}...{/if}} block is kept or left out on a boolean the generated code
 * computed and passes as the parameter named {@link #CONDITION_PREFIX} plus the condition as
 * written, so a translation keeps the condition readable and the type rules stay at generation. A
 * block alone on its line takes the line with it when it is left out. The blocks are decided BEFORE
 * the values are filled in, so a value can never open or close a block. A placeholder whose value
 * is {@code null} - an empty field, a relation that is not set - reads as nothing.
 */
public final class MailTexts {

    /**
     * The prefix of the parameter that carries a condition's outcome: {@code "#if " + condition}. No
     * placeholder name can start with it.
     */
    public static final String CONDITION_PREFIX = "#if ";

    private static final Logger LOGGER = LoggerFactory.getLogger(MailTexts.class);

    /**
     * One block, with the indentation before it and the line end after it, so a block alone on its line
     * can take the line with it.
     */
    private static final Pattern BLOCK =
            Pattern.compile("(^[ \\t]*)?\\{#if\\s([^{}]*)\\}(.*?)\\{/if\\}([ \\t]*(?:\\r?\\n|\\z))?", Pattern.DOTALL | Pattern.MULTILINE);

    private static final Pattern LEADING_LINE_END = Pattern.compile("^[ \\t]*\\r?\\n");

    private static final Pattern TRAILING_LINE_END = Pattern.compile("\\r?\\n[ \\t]*$");

    private MailTexts() {}

    /**
     * A plain-text part - a subject or a body.
     *
     * @param language the delivery language; {@code null} or blank resolves to the authored text
     * @param catalogKey the part's fully qualified catalog key, may be {@code null}
     * @param text the authored text
     * @param params the placeholder values and the condition outcomes, as alternating name and value
     * @return the rendered text
     */
    public static String text(String language, String catalogKey, String text, Object... params) {
        return render(language, catalogKey, text, false, params);
    }

    /**
     * The marked-up alternative: rendered as {@link #text(String, String, String, Object...)} renders,
     * with every filled-in value escaped through {@link Html#escape(Object)} and the authored markup
     * sent as written.
     *
     * @param language the delivery language; {@code null} or blank resolves to the authored text
     * @param catalogKey the part's fully qualified catalog key, may be {@code null}
     * @param text the authored markup
     * @param params the placeholder values and the condition outcomes, as alternating name and value
     * @return the rendered markup
     */
    public static String html(String language, String catalogKey, String text, Object... params) {
        return render(language, catalogKey, text, true, params);
    }

    /**
     * Whether a value counts as set for a {@code {#if <path>}} block: not {@code null}, a text that is
     * not blank, a boolean that is {@code true}.
     *
     * @param value the value
     * @return whether it is set
     */
    public static boolean present(Object value) {
        if (value instanceof CharSequence characters) {
            return !characters.toString()
                              .isBlank();
        }
        if (value instanceof Boolean flag) {
            return flag;
        }
        return value != null;
    }

    private static String render(String language, String catalogKey, String text, boolean html, Object... params) {
        // Resolved without parameters: the catalog text as a translator wrote it, still carrying its
        // blocks.
        String template = CheckMessages.messageIn(language, catalogKey, text);
        if (template == null || template.isEmpty()) {
            return "";
        }
        Map<String, Object> values = CatalogMessages.params(params);
        String decided = decide(template, values, catalogKey);
        Map<String, Object> filled = new LinkedHashMap<>();
        values.forEach((name, value) -> {
            if (!name.startsWith(CONDITION_PREFIX)) {
                filled.put(name, html && value != null ? Html.escape(value) : value);
            }
        });
        return CatalogMessages.interpolate(decided, filled,
                language == null || language.isBlank() ? CatalogMessages.DEFAULT_LANGUAGE : language);
    }

    private static String decide(String template, Map<String, Object> values, String catalogKey) {
        Matcher matcher = BLOCK.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String indentation = matcher.group(1);
            String lineEnd = matcher.group(4);
            boolean alone = indentation != null && lineEnd != null;
            String inner = matcher.group(3);
            String replacement;
            if (holds(matcher.group(2)
                             .trim(),
                    values, catalogKey)) {
                if (alone) {
                    // A block written over several lines keeps only its content's lines.
                    inner = TRAILING_LINE_END.matcher(LEADING_LINE_END.matcher(inner)
                                                                      .replaceFirst(""))
                                             .replaceFirst("");
                }
                replacement = nullToEmpty(indentation) + inner + nullToEmpty(lineEnd);
            } else {
                replacement = alone ? "" : nullToEmpty(indentation) + nullToEmpty(lineEnd);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static boolean holds(String condition, Map<String, Object> values, String catalogKey) {
        String name = CONDITION_PREFIX + condition;
        if (!values.containsKey(name)) {
            // A translation that rewrote the condition: the block cannot be decided, and leaving it out is the
            // reading that never shows a sentence that does not apply.
            LOGGER.warn("Mail text [{}] tests the condition [{}], which the generated code does not compute - the block is left out;"
                    + " a translation must keep a condition exactly as authored", catalogKey, condition);
            return false;
        }
        return Boolean.TRUE.equals(values.get(name));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
