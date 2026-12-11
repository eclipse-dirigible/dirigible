/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.parser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Named e-mail layouts that notify blocks share (dirigible #9251).
 *
 * <p>
 * A top-level {@code mailLayouts:} declares each layout once - a {@code name}, an {@code html}
 * and/or a {@code body}, each carrying the {@value #CONTENT} slot exactly once - and a notify block
 * picks one with {@code layout: <name>}, or inherits the model's {@code mailLayout:} default;
 * {@code layout: none} keeps a block out of the default. The layout is applied here, on the raw
 * tree and before the typed mapping: the block's {@code html} takes the place of {@value #CONTENT}
 * in the layout's {@code html}, its {@code body} in the layout's {@code body}. Every reader
 * downstream - the placeholder and relation-load checks, the mail catalogs, the four generated
 * senders - therefore sees one ordinary message whose placeholders, the layout's own included,
 * resolve exactly as a block's always did. A part the block does not write is left absent (a layout
 * never invents an {@code html} alternative), and a part the layout does not carry is sent as the
 * block wrote it.
 *
 * <p>
 * The four places a notify block is written are {@code notifications[]},
 * {@code transitions[].notify}, {@code schedules[].notify} and a process step's
 * {@code args.notify}.
 */
final class MailLayouts {

    /** The slot a layout's text carries the block's own text in. */
    static final String CONTENT = "{content}";
    /** The {@code layout:} value that keeps a block out of the model's default. */
    static final String NONE = "none";

    private static final String LAYOUTS_KEY = "mailLayouts";
    private static final String DEFAULT_KEY = "mailLayout";
    private static final String LAYOUT_KEY = "layout";
    private static final String HTML = "html";
    private static final String BODY = "body";
    private static final Set<String> LAYOUT_ENTRY_KEYS = Set.of("name", HTML, BODY);

    /** A declared layout; either text may be absent, never both. */
    private record Layout(String html, String body) {
    }

    private MailLayouts() {}

    /**
     * Removes {@code mailLayouts:} / {@code mailLayout:} from the root and every {@code layout:} from
     * the notify blocks, applying the layout each block names (or the default) to its texts.
     *
     * @param tree the SnakeYAML-loaded raw tree
     * @param issues the collecting issue list
     */
    static void expand(Object tree, List<String> issues) {
        if (!(tree instanceof Map<?, ?> root)) {
            return;
        }
        Map<String, Layout> layouts = declaredLayouts(root.remove(LAYOUTS_KEY), issues);
        Layout fallback = defaultLayout(root.remove(DEFAULT_KEY), layouts, issues);
        for (Block block : blocks(root)) {
            Layout layout = chosenLayout(block, layouts, fallback, issues);
            if (layout != null) {
                wrap(block.texts(), HTML, layout.html());
                wrap(block.texts(), BODY, layout.body());
            }
        }
    }

    private static Map<String, Layout> declaredLayouts(Object node, List<String> issues) {
        Map<String, Layout> layouts = new LinkedHashMap<>();
        if (node == null) {
            return layouts;
        }
        if (!(node instanceof List<?> entries)) {
            issues.add(LAYOUTS_KEY + " must be a list of { name, html, body } layouts");
            return layouts;
        }
        for (Object entryNode : entries) {
            if (!(entryNode instanceof Map<?, ?> entry)) {
                issues.add(LAYOUTS_KEY + " entry must be a { name, html, body } map");
                continue;
            }
            if (!(entry.get("name") instanceof String name) || name.isBlank()) {
                issues.add(LAYOUTS_KEY + " entry must declare a name");
                continue;
            }
            String subject = "mail layout [" + name + "]";
            for (Object key : entry.keySet()) {
                String authored = String.valueOf(key);
                if (!LAYOUT_ENTRY_KEYS.contains(authored)) {
                    issues.add(subject + " declares unknown key [" + authored + "]"
                            + UnknownKeyValidator.suggestion(authored, LAYOUT_ENTRY_KEYS));
                }
            }
            if (NONE.equals(name)) {
                issues.add(subject + " uses a reserved name - layout: " + NONE + " keeps a notify block out of the " + DEFAULT_KEY
                        + " default");
                continue;
            }
            String html = layoutText(subject, HTML, entry.get(HTML), issues);
            String body = layoutText(subject, BODY, entry.get(BODY), issues);
            if (entry.get(HTML) == null && entry.get(BODY) == null) {
                issues.add(subject + " declares neither html nor body - a layout wraps at least one of the two");
            }
            if (layouts.putIfAbsent(name, new Layout(html, body)) != null) {
                issues.add(subject + " is declared twice - layout names are unique");
            }
        }
        return layouts;
    }

    /** A layout's html or body, refused unless it carries the content slot exactly once. */
    private static String layoutText(String subject, String key, Object node, List<String> issues) {
        if (node == null) {
            return null;
        }
        if (!(node instanceof String text) || text.isBlank()) {
            issues.add(subject + " " + key + " must be a non-blank text carrying " + CONTENT);
            return null;
        }
        int slots = occurrences(text, CONTENT);
        if (slots != 1) {
            issues.add(subject + " " + key + " carries " + CONTENT + " " + slots + " times - write it exactly once, where the notify"
                    + " block's own " + key + " goes");
            return null;
        }
        return text;
    }

    private static Layout defaultLayout(Object node, Map<String, Layout> layouts, List<String> issues) {
        if (node == null) {
            return null;
        }
        if (!(node instanceof String name) || name.isBlank()) {
            issues.add(DEFAULT_KEY + " must name one of the " + LAYOUTS_KEY);
            return null;
        }
        return named(DEFAULT_KEY, name, layouts, issues);
    }

    private static Layout chosenLayout(Block block, Map<String, Layout> layouts, Layout fallback, List<String> issues) {
        Object node = block.texts()
                           .remove(LAYOUT_KEY);
        if (node == null) {
            return fallback;
        }
        if (!(node instanceof String name) || name.isBlank()) {
            issues.add(block.subject() + " layout must name one of the " + LAYOUTS_KEY + ", or be " + NONE);
            return null;
        }
        return NONE.equals(name) ? null : named(block.subject() + " layout", name, layouts, issues);
    }

    private static Layout named(String subject, String name, Map<String, Layout> layouts, List<String> issues) {
        Layout layout = layouts.get(name);
        if (layout == null) {
            issues.add(subject + " [" + name + "] is not declared in " + LAYOUTS_KEY + " - declared: " + layouts.keySet()
                    + UnknownKeyValidator.suggestion(name, layouts.keySet()));
        }
        return layout;
    }

    /** Puts the block's own text into the layout's slot; nothing to wrap when either side is absent. */
    @SuppressWarnings("unchecked")
    private static void wrap(Map<?, ?> notify, String key, String layoutText) {
        if (layoutText != null && notify.get(key) instanceof String own) {
            ((Map<Object, Object>) notify).put(key, layoutText.replace(CONTENT, own));
        }
    }

    private static int occurrences(String text, String token) {
        int count = 0;
        for (int at = text.indexOf(token); at >= 0; at = text.indexOf(token, at + token.length())) {
            count++;
        }
        return count;
    }

    /** A notify block of the raw tree and the subject its issues name it by. */
    private record Block(String subject, Map<?, ?> texts) {
    }

    private static List<Block> blocks(Map<?, ?> root) {
        List<Block> blocks = new ArrayList<>();
        for (Map<?, ?> notification : maps(root.get("notifications"))) {
            blocks.add(new Block("notification [" + notification.get("name") + "]", notification));
        }
        for (Map<?, ?> transition : maps(root.get("transitions"))) {
            if (transition.get("notify") instanceof Map<?, ?> notify) {
                blocks.add(new Block("transition [" + transition.get("name") + "] notify", notify));
            }
        }
        for (Map<?, ?> schedule : maps(root.get("schedules"))) {
            if (schedule.get("notify") instanceof Map<?, ?> notify) {
                blocks.add(new Block("schedule [" + schedule.get("name") + "] notify", notify));
            }
        }
        for (Map<?, ?> process : maps(root.get("processes"))) {
            for (Map<?, ?> step : maps(process.get("steps"))) {
                if (step.get("args") instanceof Map<?, ?> args && args.get("notify") instanceof Map<?, ?> notify) {
                    blocks.add(new Block("process [" + process.get("name") + "] step [" + step.get("name") + "] notify", notify));
                }
            }
        }
        return blocks;
    }

    private static List<Map<?, ?>> maps(Object node) {
        List<Map<?, ?>> maps = new ArrayList<>();
        if (node instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    maps.add(map);
                }
            }
        }
        return maps;
    }
}
