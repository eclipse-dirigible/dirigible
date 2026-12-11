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

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.tests.base.ProjectDeployer;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WrapsDriver;
import org.openqa.selenium.chromium.HasCdp;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.CollectionCondition;
import com.codeborne.selenide.Condition;
import com.codeborne.selenide.ElementsCollection;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.WebDriverRunner;

/**
 * The browser's half of a server-rendered page: Alpine and Harmonia start over the markup the
 * server sent and enhance it, once, without asking the server for anything.
 * <p>
 * {@code PagesEngineIT} proves what a search engine reads. This proves that the same markup, in a
 * browser, becomes the interactive page: Harmonia upgrades each element one time (an accordion
 * trigger gets its one button), the data the server wrote into an Alpine expression arrives intact
 * whatever characters it holds, the content the server rendered is not rendered a second time, and
 * the page makes no request for data.
 */
class PagesEngineHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "pages-engine-it";

    private static final String SITE = "/public/pages/" + PROJECT;

    /** The questions of the fixture; the last holds the characters that end a string or a tag. */
    private static final List<String> QUESTIONS =
            List.of("How long does delivery take?", "Can I return a product?", "Is the \"<Tom & Jerry's>\" mug dishwasher safe?");

    /** Collects what goes wrong in a page's scripts, in {@code window.__errors} of each document. */
    private static final String ERROR_RECORDER = """
            if (!window.__errors) {
              window.__errors = [];
              window.addEventListener('error', event => window.__errors.push(String(event.message || event)));
              window.addEventListener('unhandledrejection', event => window.__errors.push('unhandled rejection: ' + String(event.reason)));
              const error = console.error;
              console.error = function () {
                window.__errors.push(Array.from(arguments).map(String).join(' '));
                return error.apply(this, arguments);
              };
            }""";

    @Autowired
    private ProjectDeployer projectDeployer;

    @BeforeEach
    void publishTheSite() {
        projectDeployer.deploy("PagesEngineIT/" + PROJECT);
    }

    @Test
    void harmonia_enhances_the_served_markup_once_and_asks_the_server_for_nothing() {
        openRecorded(SITE + "/faq");

        // every trigger got its one button, labelled from the expression the server wrote
        ElementsCollection triggers = Selenide.$$("[data-slot='accordion-trigger']")
                                              .shouldHave(CollectionCondition.exactTexts(QUESTIONS));
        assertEquals(List.of(1L, 1L, 1L), Selenide.executeJavaScript(
                "return Array.from(document.querySelectorAll('[data-slot=\"accordion-header\"]')).map(h => h.querySelectorAll('button').length);"));

        // the answers are the server's markup: there once, hidden until asked for
        ElementsCollection answers = Selenide.$$("[data-slot='accordion-content']")
                                             .shouldHave(CollectionCondition.size(QUESTIONS.size()));
        answers.get(0)
               .shouldNotBe(Condition.visible);
        triggers.get(0)
                .click();
        answers.get(0)
               .shouldBe(Condition.visible)
               .shouldHave(Condition.exactText("Two to four working days."));
        assertEquals(1L,
                (Long) Selenide.executeJavaScript("return document.body.innerHTML.split('Two to four working days.').length - 1;"));

        // the links of the layout were upgraded as well, and stayed links
        Selenide.$$("header a[data-slot='button']")
                .shouldHave(CollectionCondition.size(2));

        assertEquals(List.of(), Selenide.executeJavaScript("return " + RecordedRequests.RECORDED + ";"), "the page asked for data");
        assertEquals(List.of(), Selenide.executeJavaScript("return window.__errors;"), "the page's scripts failed");
    }

    @Test
    void the_data_the_server_wrote_into_an_alpine_expression_arrives_intact() {
        openRecorded(SITE + "/product/tom-and-jerry");

        Selenide.$("article h1")
                .shouldHave(Condition.exactText("<b>Tom & \"Jerry's\"</b> mug"));
        Selenide.$$("[data-slot='breadcrumb-item']")
                .shouldHave(CollectionCondition.size(2));
        assertEquals("<b>Tom & \"Jerry's\"</b> mug",
                Selenide.executeJavaScript("return Alpine.$data(document.querySelector('article[x-data]')).name;"));
        assertEquals(0L, (Long) Selenide.executeJavaScript("return Alpine.$data(document.querySelector('article[x-data]')).stock;"));
        // the name is text everywhere: no element was made of it
        assertEquals(0L, (Long) Selenide.executeJavaScript("return document.querySelectorAll('article b').length;"));

        assertEquals(List.of(), Selenide.executeJavaScript("return " + RecordedRequests.RECORDED + ";"), "the page asked for data");
        assertEquals(List.of(), Selenide.executeJavaScript("return window.__errors;"), "the page's scripts failed");
    }

    /**
     * Opens a page with the recorders of its requests and of its script errors in place. The first open
     * only starts the browser the recorders are installed in.
     */
    private void openRecorded(String path) {
        browser.openPath(path);
        RecordedRequests.record();
        WebDriver driver = WebDriverRunner.getWebDriver();
        while (driver instanceof WrapsDriver wrapper) {
            driver = wrapper.getWrappedDriver();
        }
        ((HasCdp) driver).executeCdpCommand("Page.addScriptToEvaluateOnNewDocument", Map.of("source", ERROR_RECORDER));
        browser.openPath(path);
    }
}
