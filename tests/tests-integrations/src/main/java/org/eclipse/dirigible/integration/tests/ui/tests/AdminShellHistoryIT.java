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
 * The admin shell's Settings and hosted apps take the application shell's shape (#7390, #8697):
 * every pick of a setting is one browser-history entry, the route-derived breadcrumb names the page
 * (Settings and the section, or the hosted app's group and the app), on a narrow window the
 * Settings list and its detail take turns, and opening a hosted app is one entry, not the two a
 * {@code src} change on its frame used to add. Home is the Inbox, the shell's landing page.
 *
 * <p>
 * Back is {@code history.back()} on the shell window, which traverses the one joint history the
 * hosted frame's entries are part of; the driver's own back waits for a top-level load that a
 * same-document traversal never fires.
 */
class AdminShellHistoryIT extends UserInterfaceIntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(60);

    private static final String PROJECT = "adminshellit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String ADMIN_SHELL = "/services/web/admin/index.html";

    /** One entity is enough: every generated application contributes one Administration page. */
    private static final String INTENT_YAML = """
            name: adminshell
            entities:
              - name: Receipt
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: summary, type: string }
            """;

    /** The id of the Administration perspective the generated application contributes. */
    private static final String ADMIN_PERSPECTIVE = PROJECT + "-admin";

    /** The shell's address: the hash naming the page. */
    private static final String ADDRESS = "return window.location.hash;";

    private static final String HOSTED_FRAME = "document.querySelector('iframe[title=\"Application\"]')";

    /**
     * The hosted frame shows the Administration page (its address, not the blank a fresh frame starts
     * on).
     */
    private static final String HOSTED_FRAME_READY = "var f = " + HOSTED_FRAME + ";"
            + "return f && f.contentWindow && f.contentWindow.location.pathname.endsWith('/admin/index.html')"
            + " && f.contentDocument.readyState === 'complete' ? 'ready' : 'waiting';";

    /** The label the shell's sidebar shows for the generated Administration perspective. */
    private static final String ADMIN_LABEL =
            "var d = Alpine.$data(document.body);" + "var g = d.groups.find(g => g.items.some(i => i.id === arguments[0]));"
                    + "return g ? d.itemLabel(g.items.find(i => i.id === arguments[0])) + '|' + d.itemLabel(g) : 'waiting';";

    private static final By BREADCRUMB = By.cssSelector("nav[x-h-breadcrumb]");

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void every_pick_in_settings_is_one_history_entry_and_the_breadcrumb_names_it() {
        openTheAdminShell("#/settings");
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
    void a_hosted_app_is_one_history_entry_and_the_breadcrumb_names_it() {
        generateAndPublish();

        openTheAdminShell("#/inbox");
        awaitHash("#/inbox"::equals, "the shell must open on its Inbox");
        Selenide.$(BREADCRUMB)
                .shouldHave(text("Inbox"), WAIT);

        String[] labels = awaitJs(ADMIN_LABEL, label -> !"waiting".equals(label), "the generated Administration page must be listed",
                ADMIN_PERSPECTIVE).split("\\|");
        Selenide.$$("button[x-h-sidebar-menu-nav]")
                .findBy(text(labels[0]))
                .shouldBe(visible, WAIT)
                .click();
        awaitHash(("#/app/" + ADMIN_PERSPECTIVE)::equals, "opening the app must name it in the address");
        awaitJs(HOSTED_FRAME_READY, "ready"::equals, "the hosted frame must show the app");
        Selenide.$(BREADCRUMB)
                .shouldHave(text(labels[1]), WAIT)
                .shouldHave(text(labels[0]), WAIT);

        back();
        awaitHash("#/inbox"::equals, "Back from the app must leave it - opening it is one entry");

        // Home is the Inbox: from any other page the Home crumb leads there
        Selenide.$(By.id("shell-nav-issues"))
                .click();
        awaitHash("#/issues"::equals, "the sidebar opens Issues");
        Selenide.$("nav[x-h-breadcrumb] button[x-h-breadcrumb-link]")
                .shouldBe(visible, WAIT)
                .click();
        awaitHash("#/inbox"::equals, "the Home crumb must lead to the Inbox");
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

    private void openTheAdminShell(String route) {
        ide.openHomePage();
        browser.openPath(ADMIN_SHELL + route);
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

    private String awaitJs(String script, Predicate<String> expected, String message, Object... args) {
        AtomicReference<String> last = new AtomicReference<>();
        try {
            Awaitility.await()
                      .pollInSameThread() // Selenide binds the WebDriver to the test thread
                      .atMost(WAIT)
                      .pollInterval(Duration.ofMillis(250))
                      .until(() -> {
                          last.set(String.valueOf((Object) Selenide.executeJavaScript(script, args)));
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
