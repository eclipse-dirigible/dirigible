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

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Keys;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.SelenideElement;

import io.restassured.http.ContentType;

/**
 * #9210: a date follows another date plus a number of days in the form, until the user edits it.
 *
 * <p>
 * {@code follows: addDays(issuedOn, Customer.dueDays)} on an invoice's due date. In the document
 * form the due date moves when the issue date or the customer changes, before any save; once the
 * user has typed a due date of their own it stays where it is. Opening a stored invoice tells the
 * two apart by the date it holds: one equal to the computed date keeps following, any other is the
 * user's. The entity form does the same with the days read off the record itself. An input that is
 * emptied clears a followed date (#9636), and a save waits for the date still being looked up
 * (#9635).
 */
class DateFollowsHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "datefollowsit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/datefollows/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/datefollows/api";

    private static final String INTENT_YAML = """
            name: datefollows
            entities:
              - name: Customer
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: name,    type: string, length: 60 }
                  - { name: dueDays, type: integer }
              - name: Invoice
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: issuedOn, type: date }
                  - { name: due,      type: date, follows: "addDays(issuedOn, Customer.dueDays)" }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
              - name: InvoiceItem
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: comment, type: string, length: 20 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
              - name: Reminder
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: sentOn,    type: date }
                  - { name: graceDays, type: integer }
                  - { name: nextOn,    type: date, follows: "addDays(sentOn, graceDays)" }
            """;

    /**
     * What the page of the input {@code f_<property>} holds for it: whether it still follows, the date
     * the page last computed, and the date in the form.
     */
    private static final String FOLLOWED = """
            var input = document.getElementById('f_%1$s');
            if (!input || !window.Alpine) return 'not-rendered';
            var page = Alpine.$data(input);
            var follows = page.follows%1$s;
            if (!follows) return 'not-following';
            return (follows.on ? 'follows' : 'own') + '|' + (follows.value || '') + '|' + (page.form.%1$s || '');
            """;

    /** Puts a value into the form of the input {@code f_<anchor>}, as the field's own control does. */
    private static final String SET = """
            Alpine.$data(document.getElementById('f_%s')).form.%s = %s;
            """;

    /** Every read the page starts from now on answers two seconds late. */
    private static final String SLOW_LOOKUPS = """
            var send = window.fetch;
            window.fetch = async function (url, options) {
              var writes = options && ['POST', 'PUT'].includes(options.method) && !String(url).includes('/search');
              if (!writes) await new Promise(resolve => setTimeout(resolve, 2000));
              return send.apply(this, arguments);
            };
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_new_documents_due_date_follows_its_inputs_until_the_user_types_one() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int net10 = create("/customer/CustomerController", Map.of("Name", "Net ten", "DueDays", 10));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/create");
        assertFollowed("Due", "follows||", "a new invoice has no due date and nothing to compute one from");

        // An input alone moves nothing: there is no customer to read the days from.
        set("Due", "IssuedOn", "'2026-03-10'");
        set("Due", "Customer", "'" + net30 + "'");
        assertFollowed("Due", "follows|2026-04-09|2026-04-09", "the due date is the issue date plus the customer's days");
        set("Due", "Customer", "'" + net10 + "'");
        assertFollowed("Due", "follows|2026-03-20|2026-03-20", "another customer moves the due date by that customer's days");
        set("Due", "IssuedOn", "'2026-03-25'");
        assertFollowed("Due", "follows|2026-04-04|2026-04-04", "another issue date moves the due date");

        // The user's own due date, typed into the picker and committed by leaving it.
        Selenide.$("#f_Due")
                .clear();
        Selenide.$("#f_Due")
                .sendKeys("2026-05-05", Keys.TAB);
        assertFollowed("Due", "own|2026-04-04|2026-05-05", "a typed due date is the user's own");
        set("Due", "IssuedOn", "'2026-03-26'");
        assertFollowed("Due", "own|2026-04-05|2026-05-05", "the user's due date stays when the issue date changes");
        set("Due", "Customer", "'" + net30 + "'");
        assertFollowed("Due", "own|2026-04-25|2026-05-05", "the user's due date stays when the customer changes");
    }

    @Test
    void a_stored_due_date_follows_only_while_it_is_the_computed_one() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int followed = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10"));
        int own = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10", "Due", "2026-03-15"));
        ide.openHomePage();

        browser.openPath(APP + "/Invoice/" + followed + "/edit");
        assertFollowed("Due", "follows|2026-04-09|2026-04-09", "the stored due date is the computed one, so it still follows");
        set("Due", "IssuedOn", "'2026-03-11'");
        assertFollowed("Due", "follows|2026-04-10|2026-04-10", "changing the issue date of a draft moves its due date before save");

        // The edit above is left unsaved on purpose: mark it as the page's starting state, or leaving
        // the page stops at the unsaved-changes guard.
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Due')).markPristine();");
        browser.openPath(APP + "/Invoice/" + own + "/edit");
        assertFollowed("Due", "own|2026-04-09|2026-03-15", "a stored due date other than the computed one is the user's");
        set("Due", "IssuedOn", "'2026-03-11'");
        assertFollowed("Due", "own|2026-04-10|2026-03-15", "the user's stored due date stays when the issue date changes");
    }

    @Test
    void an_entity_form_follows_days_held_by_the_record_itself() {
        generateAndPublish();
        ide.openHomePage();
        browser.openPath(APP + "/Reminder/create");
        assertFollowed("NextOn", "follows||", "a new reminder has nothing to compute its next date from");
        set("NextOn", "SentOn", "'2028-02-25'");
        set("NextOn", "GraceDays", "7");
        assertFollowed("NextOn", "follows|2028-03-03|2028-03-03", "the next date is the sent date plus the grace days");
        set("NextOn", "GraceDays", "8");
        assertFollowed("NextOn", "follows|2028-03-04|2028-03-04", "other grace days move the next date");
    }

    @Test
    void an_emptied_input_clears_the_followed_date_and_never_the_users_own() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int own = create("/invoice/InvoiceController", Map.of("IssuedOn", "2026-03-10", "Due", "2026-03-15"));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/create");
        type("IssuedOn", "2026-03-10");
        set("Due", "Customer", "'" + net30 + "'");
        assertFollowed("Due", "follows|2026-04-09|2026-04-09", "the due date is the issue date plus the customer's days");
        type("IssuedOn", Keys.DELETE.toString());
        assertFollowed("Due", "follows||", "without an issue date there is no due date to show (#9636)");
        type("IssuedOn", "2026-03-11");
        assertFollowed("Due", "follows|2026-04-10|2026-04-10", "a new issue date computes one again");
        set("Due", "Customer", "''");
        assertFollowed("Due", "follows||", "without a customer there are no days to add");
        set("Due", "Customer", "'" + net30 + "'");
        assertFollowed("Due", "follows|2026-04-10|2026-04-10", "the customer brings the due date back");

        type("Due", "2026-05-05");
        type("IssuedOn", Keys.DELETE.toString());
        assertFollowed("Due", "own||2026-05-05", "the user's due date stays without an issue date");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Due')).markPristine();");

        browser.openPath(APP + "/Invoice/" + own + "/edit");
        assertFollowed("Due", "own||2026-03-15", "opening a stored due date without a customer clears nothing");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Due')).markPristine();");

        browser.openPath(APP + "/Reminder/create");
        type("SentOn", "2028-02-25");
        set("NextOn", "GraceDays", "7");
        assertFollowed("NextOn", "follows|2028-03-03|2028-03-03", "the next date is the sent date plus the grace days");
        type("SentOn", Keys.DELETE.toString());
        assertFollowed("NextOn", "follows||", "without a sent date there is no next date");
    }

    @Test
    void a_save_waits_for_the_due_date_of_what_was_just_entered() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int net10 = create("/customer/CustomerController", Map.of("Name", "Net ten", "DueDays", 10));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/create");
        type("IssuedOn", "2026-03-10");
        set("Due", "Customer", "'" + net30 + "'");
        assertFollowed("Due", "follows|2026-04-09|2026-04-09", "the due date is the issue date plus the customer's days");
        // The customer's days take a while to arrive; the save is pressed before they do.
        Selenide.executeJavaScript(SLOW_LOOKUPS + SET.formatted("Due", "Customer", "'" + net10 + "'")
                + "Alpine.$data(document.getElementById('f_Due')).save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/invoice/InvoiceController/1")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Due", equalTo("2026-03-20")),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    /** Replaces the text of the picker {@code f_<property>} and leaves the field, as a user does. */
    private static void type(String property, String text) {
        SelenideElement input = Selenide.$("#f_" + property);
        input.shouldBe(Condition.visible)
             .sendKeys(Keys.END);
        input.sendKeys(Keys.chord(Keys.SHIFT, Keys.HOME), text, Keys.TAB);
    }

    private void set(String anchor, String property, String jsValue) {
        Selenide.executeJavaScript(SET.formatted(anchor, property, jsValue));
    }

    /** Polls until the page holds {@code expected} for the property, and asserts the last reading. */
    private void assertFollowed(String property, String expected, String message) {
        String script = FOLLOWED.formatted(property);
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(script);
            if (expected.equals(value)) {
                break;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        assertEquals(expected, value, message);
    }

    private int create(String controller, Map<String, Object> body) {
        AtomicReference<Integer> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType(ContentType.JSON)
                                                        .body(body)
                                                        .when()
                                                        .post(API + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")));
        return id.get();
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

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
