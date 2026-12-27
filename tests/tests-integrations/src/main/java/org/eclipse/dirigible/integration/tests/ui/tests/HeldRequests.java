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

import java.util.Map;

import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WrapsDriver;
import org.openqa.selenium.chromium.HasCdp;

import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.WebDriverRunner;

/**
 * Holds the {@code fetch} requests of a page whose URL contains a given text until the test lets
 * them go, so a test can decide which of two answers a page gets first instead of delaying one and
 * hoping the other is faster.
 */
final class HeldRequests {

    private static final String HELD_KEY = "it.heldRequests";

    private static final String HOLDER = """
            (() => {
              let held = null;
              try { held = sessionStorage.getItem('%s'); } catch (e) { /* a page without storage holds nothing */ }
              if (!held || window.__releaseHeldRequests) return;
              const released = new Promise((resolve) => { window.__releaseHeldRequests = resolve; });
              const fetched = window.fetch;
              window.fetch = function (input) {
                const send = () => fetched.apply(this, arguments);
                const url = String(input && input.url ? input.url : input);
                return url.includes(held) ? released.then(send) : send();
              };
            })();""".formatted(HELD_KEY);

    private HeldRequests() {}

    /**
     * Holds the matching requests of every document the current tab loads from now on. The tab must
     * show a page of the application, whose session storage carries the text.
     */
    static void hold(String urlPart) {
        WebDriver driver = WebDriverRunner.getWebDriver();
        while (driver instanceof WrapsDriver wrapper) {
            driver = wrapper.getWrappedDriver();
        }
        ((HasCdp) driver).executeCdpCommand("Page.addScriptToEvaluateOnNewDocument", Map.of("source", HOLDER));
        Selenide.executeJavaScript("sessionStorage.setItem(arguments[0], arguments[1]);", HELD_KEY, urlPart);
    }

    /** Lets the requests the current document held go; the documents loaded later still hold theirs. */
    static void release() {
        Selenide.executeJavaScript("window.__releaseHeldRequests();");
    }

    /** Documents loaded from now on hold nothing. */
    static void stopHolding() {
        Selenide.executeJavaScript("sessionStorage.removeItem(arguments[0]);", HELD_KEY);
    }
}
