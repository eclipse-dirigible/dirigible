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

import static com.codeborne.selenide.Condition.text;
import static com.codeborne.selenide.Condition.visible;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.Dimension;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.WebDriverRunner;

/**
 * The personal shell's Settings and hosted apps take the application shell's shape (#7390, #8697):
 * every pick of a setting is one browser-history entry, the route-derived breadcrumb names the page
 * (Settings and the section, or the hosted app and the page it shows), on a narrow window the
 * Settings list and its detail take turns, and opening a hosted app is one entry, not the two a
 * {@code src} change on its frame used to add. Home is the Inbox, the shell's landing page, and the
 * shell's own Act as entry stays in the user menu.
 *
 * <p>
 * Back is {@code history.back()} on the shell window, which traverses the one joint history the
 * hosted frame's entries are part of; the driver's own back waits for a top-level load that a
 * same-document traversal never fires.
 */
class PersonalShellHistoryIT extends UserInterfaceIntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(60);

    private static final String PROJECT = "personalshellit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String PERSONAL_SHELL = "/services/web/personal/index.html";

    /** A personal surface: Receipt belongs to the Person its personal relation names. */
    private static final String INTENT_YAML = """
            name: personalshell
            entities:
              - name: Person
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, required: true, unique: true, length: 320 }
              - name: Receipt
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: summary, type: string }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true, personal: true }
            """;

    /** The shell's address: the hash naming the page. */
    private static final String ADDRESS = "return window.location.hash;";

    private static final String HOSTED_FRAME = "document.querySelector('iframe[title=\"Application\"]')";

    /** The hosted frame is rendered and its app has booted its router. */
    private static final String HOSTED_FRAME_READY = "var f = " + HOSTED_FRAME + ";"
            + "return f && f.contentWindow && f.contentWindow.PineconeRouter && f.contentDocument.readyState === 'complete' ? 'ready' : 'waiting';";

    private static final By BREADCRUMB = By.cssSelector("nav[x-h-breadcrumb]");

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void every_pick_in_settings_is_one_history_entry_and_the_breadcrumb_names_it() {
        openThePersonalShell("#/settings");
        awaitHash("#/settings"::equals, "the shell must open on its Settings");
        Selenide.$(BREADCRUMB)
                .shouldHave(text("Settings"), WAIT);

        pick("globe");
        awaitHash("#/settings/region-language"::equals, "picking Region & Language must name it in the address");
        Selenide.$(BREADCRUMB)
                .shouldHave(text("Region & Language"), WAIT);

        pick("sliders-horizontal");
        awaitHash("#/settings/tenant-configuration"::equals, "picking Tenant Configuration must name it in the address");
        Selenide.$(BREADCRUMB)
                .shouldHave(text("Tenant Configuration"), WAIT);

        back();
        awaitHash("#/settings/region-language"::equals, "Back must return to the section picked before");
        back();
        awaitHash("#/settings"::equals, "Back must return to the list alone");

        // a narrow window: the list and the detail take turns, and the back bar names what is open
        WebDriverRunner.getWebDriver()
                       .manage()
                       .window()
                       .setSize(new Dimension(800, 900));
        pick("globe");
        awaitHash("#/settings/region-language"::equals, "picking Region & Language must name it in the address");
        Selenide.$(By.xpath("//div[@id='app']//button[.//*[@data-lucide='globe']]"))
                .shouldNotBe(visible, WAIT);
        Selenide.$(By.xpath("//div[@id='app']//*[@x-h-toolbar-title]"))
                .shouldHave(text("Region & Language"), WAIT);
        Selenide.$(By.xpath("//div[@id='app']//button[.//*[@data-lucide='arrow-left']]"))
                .shouldBe(visible, WAIT)
                .click();
        awaitHash("#/settings"::equals, "the back bar must return to the list");
        Selenide.$(By.xpath("//div[@id='app']//button[.//*[@data-lucide='globe']]"))
                .shouldBe(visible, WAIT);
    }

    @Test
    void a_hosted_app_is_one_history_entry_and_the_breadcrumb_names_its_page() {
        generateAndPublish();

        openThePersonalShell("#/inbox");
        awaitHash("#/inbox"::equals, "the shell must open on its Inbox");
        Selenide.$(BREADCRUMB)
                .shouldHave(text("Inbox"), WAIT);

        Selenide.$$("button[x-h-sidebar-menu-nav]")
                .findBy(text("Receipt"))
                .shouldBe(visible, WAIT)
                .click();
        String list = awaitHash(hash -> hash.startsWith("#/app/") && hash.endsWith("/my/Receipt"),
                "opening the app must name its landing page in the address");
        awaitJs(HOSTED_FRAME_READY, "ready"::equals, "the hosted frame must show the app");

        // the app's own navigation is mirrored into the address and named by the breadcrumb
        Selenide.executeJavaScript(HOSTED_FRAME + ".contentWindow.PineconeRouter.navigate('/my/Receipt/create');");
        awaitHash((list + "/create")::equals, "the app's create route must reach the address");
        Selenide.$(BREADCRUMB)
                .shouldHave(text("Create"), WAIT);

        back();
        awaitHash(list::equals, "Back must step back inside the app, to its list");
        back();
        awaitHash("#/inbox"::equals, "Back from the app's landing page must leave it - opening it is one entry");

        // Home is the Inbox: from any other page the Home crumb leads there
        Selenide.$(By.id("shell-nav-issues"))
                .click();
        awaitHash("#/issues"::equals, "the sidebar opens Issues");
        Selenide.$("nav[x-h-breadcrumb] button[x-h-breadcrumb-link]")
                .shouldBe(visible, WAIT)
                .click();
        awaitHash("#/inbox"::equals, "the Home crumb must lead to the Inbox");

        // the personal shell's own Act as entry is still offered to an administrator
        Selenide.$(By.id("user-menu-trigger"))
                .click();
        Selenide.$(By.xpath("//li[@x-h-menu-item][.//*[@data-lucide='user-round-cog']]"))
                .shouldBe(visible, WAIT);
    }

    @AfterEach
    void restoreTheWindow() {
        WebDriverRunner.getWebDriver()
                       .manage()
                       .window()
                       .setSize(new Dimension(1920, 1080));
    }

    @AfterEach
    void cleanup() {
        if (!repository.hasCollection(PROJECT_PATH)) {
            return;
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        repository.removeCollection(PROJECT_PATH);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void openThePersonalShell(String route) {
        ide.openHomePage();
        browser.openPath(PERSONAL_SHELL + route);
        Selenide.$(By.id("user-menu-trigger"))
                .shouldBe(visible, WAIT);
    }

    /** Pick a built-in Settings section by its list icon. */
    private void pick(String icon) {
        Selenide.$(By.xpath("//div[@id='app']//button[.//*[@data-lucide='" + icon + "']]"))
                .shouldBe(visible, WAIT)
                .click();
    }

    private void back() {
        Selenide.executeJavaScript("window.history.back();");
    }

    private String awaitHash(Predicate<String> expected, String message) {
        return awaitJs(ADDRESS, expected, message);
    }

    private String awaitJs(String script, Predicate<String> expected, String message) {
        AtomicReference<String> last = new AtomicReference<>();
        try {
            Awaitility.await()
                      .pollInSameThread() // Selenide binds the WebDriver to the test thread
                      .atMost(WAIT)
                      .pollInterval(Duration.ofMillis(250))
                      .until(() -> {
                          last.set(String.valueOf((Object) Selenide.executeJavaScript(script)));
                          return expected.test(last.get());
                      });
        } catch (ConditionTimeoutException e) {
            fail(message + " (last seen: " + last.get() + ")", e);
        }
        return last.get();
    }

    private void generateAndPublish() {
        String path = PROJECT_PATH + "/app.intent";
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        }
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post(GENERATE_URL)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
