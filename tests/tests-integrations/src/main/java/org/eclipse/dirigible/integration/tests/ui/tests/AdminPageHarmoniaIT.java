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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;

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
import com.codeborne.selenide.SelenideElement;
import com.codeborne.selenide.WebDriverRunner;

/**
 * The generated Administration page takes the Harmonia 3 shape (#7390): the module's entities and
 * the selected one share a split, every place is a hash route that the Administration shell mirrors
 * and names in its breadcrumb (App, Entity, Create / Edit), so each action is one Back step; a
 * refusal is shown in an alert, a relation reads its label, a delete is confirmed in a dialog, and
 * on a narrow window the list and the entity take turns.
 *
 * <p>
 * The page runs in the shell's frame: the breadcrumb and the address are read in the shell, the
 * page itself inside the frame. Back is {@code history.back()} on the shell window, which traverses
 * the one joint history the frame's entries are part of.
 */
class AdminPageHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(60);

    private static final String PROJECT = "adminpageit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String ADMIN_SHELL = "/services/web/admin/index.html";

    /** An item names its category: the relation the page must show by its label. */
    private static final String INTENT_YAML = """
            name: adminpage
            entities:
              - name: Category
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Item
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
                relations:
                  - { name: Category, kind: manyToOne, to: Category }
            seeds:
              - name: categories
                entity: Category
                rows:
                  - { id: 1, name: Books }
            """;

    /** The id of the Administration perspective the generated application contributes. */
    private static final String ADMIN_PERSPECTIVE = PROJECT + "-admin";

    private static final String APP_HASH = "#/app/" + ADMIN_PERSPECTIVE;

    private static final String HOSTED_FRAME = "document.querySelector('iframe[title=\"Application\"]')";

    /** The hosted frame shows the Administration page and its routes are running. */
    private static final String HOSTED_FRAME_READY = "var f = " + HOSTED_FRAME + ";"
            + "return f && f.contentWindow && f.contentWindow.location.pathname.endsWith('/admin/index.html')"
            + " && f.contentWindow.PineconeRouter && f.contentDocument.readyState === 'complete' ? 'ready' : 'waiting';";

    /** The label the shell's sidebar shows for the generated Administration perspective. */
    private static final String ADMIN_LABEL =
            "var d = Alpine.$data(document.body);" + "var g = d.groups.find(g => g.items.some(i => i.id === arguments[0]));"
                    + "return g ? d.itemLabel(g.items.find(i => i.id === arguments[0])) : 'waiting';";

    /** An item written through the generated controller, as any application write: the row to see. */
    private static final String SEED_ITEM =
            "var done = arguments[arguments.length - 1];" + "var api = window.AdminConfig.entities.find(e => e.name === 'Item').api;"
                    + "fetch(api, { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },"
                    + "  body: JSON.stringify({ Name: 'Seeded', Category: 1 }) }).then(r => done(String(r.status)), e => done(String(e)));";

    private static final By BREADCRUMB = By.cssSelector("nav[x-h-breadcrumb]");

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void the_administration_page_is_routed_named_and_corrects_records() {
        generateAndPublish();

        ide.openHomePage();
        browser.openPath(ADMIN_SHELL + "#/inbox");
        Selenide.$(By.id("user-menu-trigger"))
                .shouldBe(visible, WAIT);
        awaitHash("#/inbox"::equals, "the shell must open on its Inbox");

        String label = awaitJs(ADMIN_LABEL, value -> !"waiting".equals(value), "the generated Administration page must be listed",
                ADMIN_PERSPECTIVE);
        Selenide.$$("button[x-h-sidebar-menu-nav]")
                .findBy(text(label))
                .shouldBe(visible, WAIT)
                .click();
        awaitHash(APP_HASH::equals, "opening the app must name it in the address");
        awaitJs(HOSTED_FRAME_READY, "ready"::equals, "the hosted frame must run the Administration page");
        String seeded = fromFrame(() -> String.valueOf((Object) Selenide.executeAsyncJavaScript(SEED_ITEM)));
        assertTrue(seeded.startsWith("20"), "the seeded item must be created: HTTP " + seeded);

        // nothing selected: the entities and the hint
        inFrame(() -> Selenide.$(By.xpath("//*[@x-h-info-page-title]"))
                              .shouldHave(text("Select an entity"), WAIT));

        // an entity is one entry, named by the breadcrumb; a relation reads its label with the key
        inFrame(() -> entityButton("Item").click());
        awaitHash((APP_HASH + "/Item")::equals, "picking an entity must name it in the address");
        Selenide.$(BREADCRUMB)
                .shouldHave(text("Item"), WAIT);
        inFrame(() -> Selenide.$(By.xpath("//table//td[normalize-space(.)='Books (1)']"))
                              .shouldBe(visible, WAIT));

        // a new record: one entry; a refusal shows its reason in the alert and the editor stays
        inFrame(() -> button("New").click());
        awaitHash((APP_HASH + "/Item/create")::equals, "New must name the create page in the address");
        Selenide.$(BREADCRUMB)
                .shouldHave(text("Create"), WAIT);
        inFrame(() -> {
            button("Create").click();
            Selenide.$$("[x-h-alert][role='alert']")
                    .findBy(visible)
                    .shouldHave(text("Name"), WAIT);
            Selenide.$(By.id("a_Name"))
                    .setValue("Typed");
            button("Create").click();
        });
        awaitHash((APP_HASH + "/Item")::equals, "a saved record must return to the list it was opened from");
        inFrame(() -> Selenide.$(By.xpath("//table//td[normalize-space(.)='Typed']"))
                              .shouldBe(visible, WAIT));

        // a row opens its record, one entry; the save returns to the list
        inFrame(() -> Selenide.$(By.xpath("//table//td[normalize-space(.)='Typed']"))
                              .click());
        String edit = awaitHash(hash -> hash.startsWith(APP_HASH + "/Item/") && hash.endsWith("/edit"), "a row must open its record");
        Selenide.$(BREADCRUMB)
                .shouldHave(text("Edit"), WAIT);
        inFrame(() -> {
            Selenide.$("[data-unsaved-changes]")
                    .shouldNotBe(visible);
            Selenide.$(By.id("a_Name"))
                    .setValue("Renamed");
            // a change is marked, and discarding it is confirmed first: Keep editing stays on the record
            Selenide.$("[data-unsaved-changes]")
                    .shouldBe(visible, WAIT);
            button("Discard").click();
            Selenide.$("[data-discard-dialog]")
                    .shouldBe(visible, WAIT);
            Selenide.$("[data-discard-dialog]")
                    .$$("button")
                    .findBy(text("Keep editing"))
                    .click();
            Selenide.$("[data-discard-dialog]")
                    .shouldNotBe(visible, WAIT);
        });
        awaitHash(edit::equals, "Keep editing must stay on the record");
        inFrame(() -> {
            button("Save").click();
            Selenide.$(By.xpath("//table//td[normalize-space(.)='Renamed']"))
                    .shouldBe(visible, WAIT);
        });
        awaitHash((APP_HASH + "/Item")::equals, "the saved record must return to the list it was opened from");

        // the record's address is a place of its own: Forward reopens it, Back leaves it
        forward();
        awaitHash(edit::equals, "Forward must reopen the record");
        inFrame(() -> Selenide.$(By.id("a_Name"))
                              .shouldBe(visible, WAIT));
        back();
        awaitHash((APP_HASH + "/Item")::equals, "Back must leave the record");

        // a delete is confirmed in a dialog first
        inFrame(() -> {
            Selenide.$(By.xpath("//table//tr[.//td[normalize-space(.)='Renamed']]//td[@data-row-actions]//button"))
                    .shouldBe(visible, WAIT)
                    .click();
            Selenide.$("[data-delete-dialog]")
                    .shouldBe(visible, WAIT)
                    .shouldHave(text("Item #"), WAIT);
            Selenide.$("[data-delete-dialog] [x-h-dialog-footer] button[data-variant='negative']")
                    .click();
            Selenide.$(By.xpath("//table//td[normalize-space(.)='Renamed']"))
                    .shouldNot(visible, WAIT);
        });

        // Back steps out the way in: the entity list, then the Inbox
        back();
        awaitHash(APP_HASH::equals, "Back must return to the entity list");
        back();
        awaitHash("#/inbox"::equals, "Back from the app's first page must leave it - opening it is one entry");

        // a narrow window: the list and the entity take turns, the back bar returns to the list
        Selenide.$$("button[x-h-sidebar-menu-nav]")
                .findBy(text(label))
                .click();
        awaitHash(APP_HASH::equals, "opening the app must name it in the address");
        WebDriverRunner.getWebDriver()
                       .manage()
                       .window()
                       .setSize(new Dimension(800, 900));
        awaitJs(HOSTED_FRAME_READY, "ready"::equals, "the hosted frame must run the Administration page");
        inFrame(() -> entityButton("Item").click());
        awaitHash((APP_HASH + "/Item")::equals, "picking an entity must name it in the address");
        inFrame(() -> {
            entityButton("Item").shouldNotBe(visible, WAIT);
            Selenide.$(By.xpath("//button[.//*[@data-lucide='arrow-left']]"))
                    .shouldBe(visible, WAIT)
                    .click();
            entityButton("Item").shouldBe(visible, WAIT);
        });
        awaitHash(APP_HASH::equals, "the back bar must return to the entity list");
    }

    @AfterEach
    void restoreTheWindow() {
        Selenide.switchTo()
                .defaultContent();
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

    private static SelenideElement entityButton(String name) {
        return Selenide.$(By.xpath("//ul[@x-h-list]//button[contains(normalize-space(.), '" + name + "')]"));
    }

    private static SelenideElement button(String name) {
        return Selenide.$$("button")
                       .filterBy(visible)
                       .findBy(text(name));
    }

    /** Act inside the hosted frame, then return to the shell. */
    private static void inFrame(Runnable action) {
        fromFrame(() -> {
            action.run();
            return null;
        });
    }

    /** Read something inside the hosted frame, then return to the shell. */
    private static <T> T fromFrame(Supplier<T> action) {
        Selenide.switchTo()
                .frame(Selenide.$("iframe[title='Application']"));
        try {
            return action.get();
        } finally {
            Selenide.switchTo()
                    .defaultContent();
        }
    }

    private void back() {
        Selenide.executeJavaScript("window.history.back();");
    }

    private void forward() {
        Selenide.executeJavaScript("window.history.forward();");
    }

    private String awaitHash(Predicate<String> expected, String message) {
        return awaitJs("return window.location.hash;", expected, message);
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
