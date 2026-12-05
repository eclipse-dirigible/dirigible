/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;

import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;

/**
 * #9176: Settings → Region & Language offers the display formats as two dropdowns of presets -
 * dates and numbers, each option named by its own example - instead of three pattern fields, and a
 * picked preset re-formats the pages at once, with no Apply button.
 */
class DisplayFormatPresetsIT extends UserInterfaceIntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(60);

    private static final String APPLICATION_SHELL = "/services/web/application/index.html";

    @Test
    void the_display_formats_are_picked_from_presets_and_applied() {
        // the sign-in redirect drops a hash, so the shell is opened first and routed after
        ide.openPath(APPLICATION_SHELL);
        awaitTrue("return !!(window.Alpine && Alpine.store('formats'));");
        Selenide.executeJavaScript("location.hash = '#/settings/region-language';");

        // the two dropdowns, each option its own example
        Selenide.$("input[aria-label='Date and time format']")
                .shouldBe(Condition.exist, WAIT);
        Selenide.$("input[aria-label='Number format']")
                .shouldBe(Condition.exist, WAIT);
        assertEquals("2026-12-05 17:02:31|05.12.2026 17:02:31|12/05/2026 5:02:31 PM",
                Selenide.executeJavaScript("return Alpine.store('formats').dateOptions().map(function (o) { return o.text; }).join('|');"));
        assertEquals("1 234.56|1.234,56|1,234.56", Selenide.executeJavaScript(
                "return Alpine.store('formats').numberOptions().map(function (o) { return o.text; }).join('|');"));

        // pick USA dates, then European numbers, as the dropdowns' x-model does - each pick applies itself
        // and reloads the page, with no Apply button
        Selenide.executeJavaScript("Alpine.store('formats').dates = 'usa';");
        awaitTrue("return !!(window.Alpine && Alpine.store('formats') && Alpine.store('formats').dates === 'usa');");
        Selenide.executeJavaScript("Alpine.store('formats').numbers = 'europe';");
        awaitTrue("return !!(window.Alpine && Alpine.store('formats') && Alpine.store('formats').numbers === 'europe');");

        assertEquals("12/05/2026 5:02:31 PM",
                Selenide.executeJavaScript("return HarmoniaFormat.value(new Date(2026, 11, 5, 17, 2, 31), true);"));
        assertEquals("1.234,5", Selenide.executeJavaScript("return HarmoniaFormat.number(1234.5, '#,##0.0');"));
        assertEquals("europe", Selenide.executeJavaScript("return Alpine.store('formats').numbers;"));
    }

    /** Polls a script until it answers true - the page reloads after Apply. */
    private static void awaitTrue(String script) {
        long deadline = System.currentTimeMillis() + WAIT.toMillis();
        while (!Boolean.TRUE.equals(Selenide.executeJavaScript(script))) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("timed out waiting for: " + script);
            }
            Selenide.sleep(250);
        }
    }

    @AfterEach
    void resetFormats() {
        Selenide.executeJavaScript(
                "localStorage.removeItem('codbex.harmonia.format.date');" + "localStorage.removeItem('codbex.harmonia.format.datetime');"
                        + "localStorage.removeItem('codbex.harmonia.format.number');");
    }
}
