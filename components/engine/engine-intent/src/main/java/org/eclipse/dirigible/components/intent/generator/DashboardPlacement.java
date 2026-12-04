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

import org.eclipse.dirigible.components.intent.model.CustomWidgetIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.model.WidgetIntent;

/**
 * Where a widget sits on the dashboard (#8916): the {@code section} (tab) it belongs to, its
 * {@code order} within it and its {@code size}. The keys are the same on a report's {@code widget:}
 * and on a custom {@code widgets:} entry, so both emit them, and are judged, in one place.
 *
 * <p>
 * The dashboard shows a widget only inside a section, so a widget without one is reported as an
 * advisory - the parser refuses a malformed key, but an absent one is a legal intent whose tile is
 * simply never shown - as is a section too full to read.
 */
public final class DashboardPlacement {

    /** More number tiles in one section than this stop reading as indicators. */
    static final int MAX_NUMBER_TILES = 8;

    /**
     * More large tiles (lists, charts, pages) in one section than this make it a scroll, not a page.
     */
    static final int MAX_LARGE_TILES = 6;

    private DashboardPlacement() {}

    /**
     * Writes the placement keys a widget declares into its emitted block; an absent key is not written.
     *
     * @param target the widget's emitted block
     * @param order the authored order, or {@code null}
     * @param size the authored size, or {@code null}
     * @param section the authored section, or {@code null}
     */
    public static void put(Map<String, Object> target, Integer order, String size, String section) {
        if (order != null) {
            target.put("order", order);
        }
        if (size != null && !size.isBlank()) {
            target.put("size", size.trim());
        }
        if (section != null && !section.isBlank()) {
            target.put("section", section.trim());
        }
    }

    /**
     * The advisories about the model's dashboard: each widget that has no section (it is not shown),
     * and each section holding more tiles than it reads well with.
     *
     * @param model the intent model
     * @return the advisories, in the order the widgets are declared
     */
    public static List<String> advisories(IntentModel model) {
        List<String> advisories = new ArrayList<>();
        Map<String, int[]> tilesBySection = new LinkedHashMap<>();
        for (CustomWidgetIntent widget : model.getWidgets()) {
            tally(advisories, tilesBySection, "widget [" + widget.getName() + "]", widget.getSection(), !"page".equals(widget.getKind()));
        }
        for (ReportIntent report : model.getReports()) {
            WidgetIntent widget = report.getWidget();
            if (widget != null) {
                String kind = widget.getKind();
                boolean number = kind == null || "count".equals(kind.trim()) || "value".equals(kind.trim());
                tally(advisories, tilesBySection, "report [" + report.getName() + "] widget", widget.getSection(), number);
            }
        }
        tilesBySection.forEach((section, tiles) -> {
            if (tiles[0] > MAX_NUMBER_TILES) {
                advisories.add("dashboard section [" + section + "] holds " + tiles[0] + " number tiles - more than " + MAX_NUMBER_TILES
                        + " stop reading as indicators; split it into sections");
            }
            if (tiles[1] > MAX_LARGE_TILES) {
                advisories.add("dashboard section [" + section + "] holds " + tiles[1] + " large tiles (lists, charts, pages) - more than "
                        + MAX_LARGE_TILES + " make it a scroll rather than a page; split it into sections");
            }
        });
        return advisories;
    }

    private static void tally(List<String> advisories, Map<String, int[]> tilesBySection, String subject, String section, boolean number) {
        if (section == null || section.isBlank()) {
            advisories.add(subject + " is not shown on the dashboard because it has no section - add `section:` to place it");
            return;
        }
        tilesBySection.computeIfAbsent(section.trim(), key -> new int[2])[number ? 0 : 1]++;
    }
}
