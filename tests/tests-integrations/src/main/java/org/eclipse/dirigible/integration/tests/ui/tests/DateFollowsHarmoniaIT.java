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
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Keys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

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
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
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
              - name: Notice
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: servedOn, type: date }
                  - { name: endsOn,   type: date, required: true, follows: "addDays(servedOn, Customer.dueDays)" }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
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

    /** The reads of one customer fail until {@code window.reachable()} is called. */
    private static final String UNREACHABLE_CUSTOMER = """
            var send = window.fetch;
            window.fetch = async function (url) {
              if (String(url).endsWith('/CustomerController/%d')) throw new Error('the server is not reachable');
              return send.apply(this, arguments);
            };
            window.reachable = () => { window.fetch = send; };
            """;

    /** The days of one customer arrive empty, as the server answers a caller they are withheld from. */
    private static final String WITHHELD_DAYS = """
            var send = window.fetch;
            window.fetch = async function (url) {
              var response = await send.apply(this, arguments);
              if (!String(url).endsWith('/CustomerController/%d')) return response;
              var customer = await response.json();
              customer.DueDays = null;
              return new Response(JSON.stringify(customer), { status: 200, headers: { 'Content-Type': 'application/json' } });
            };
            """;

    /** The reads of one customer take five seconds. */
    private static final String SLOW_CUSTOMER = """
            var send = window.fetch;
            window.fetch = async function (url) {
              if (String(url).endsWith('/CustomerController/%d')) await new Promise(resolve => setTimeout(resolve, 5000));
              return send.apply(this, arguments);
            };
            """;

    private static boolean published;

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
        assertFollowed("Due", "follows||2026-03-15", "opening a stored due date without a customer clears nothing");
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
        int previous = create("/invoice/InvoiceController", Map.of("Customer", net30));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/create");
        type("IssuedOn", "2026-03-10");
        set("Due", "Customer", "'" + net30 + "'");
        assertFollowed("Due", "follows|2026-04-09|2026-04-09", "the due date is the issue date plus the customer's days");
        // The customer's days take a while to arrive; the save is pressed before they do.
        Selenide.executeJavaScript(SLOW_LOOKUPS + SET.formatted("Due", "Customer", "'" + net10 + "'")
                + "Alpine.$data(document.getElementById('f_Due')).save();");
        assertStored(previous + 1, "Due", "2026-03-20");
    }

    @Test
    void a_saved_edit_stores_the_date_the_form_shows() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int invoice = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10"));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/" + invoice + "/edit");
        assertFollowed("Due", "follows|2026-04-09|2026-04-09", "the stored due date is the computed one");
        type("IssuedOn", Keys.DELETE.toString());
        assertFollowed("Due", "follows||", "without an issue date there is no due date to show");
        save();
        assertStored(invoice, "IssuedOn", null);
        assertStored(invoice, "Due", null);
    }

    @Test
    void a_save_after_a_failed_lookup_leaves_the_date_to_the_server() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int net10 = create("/customer/CustomerController", Map.of("Name", "Net ten", "DueDays", 10));
        int invoice = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10"));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/" + invoice + "/edit");
        assertFollowed("Due", "follows|2026-04-09|2026-04-09", "the stored due date is the computed one");
        Selenide.executeJavaScript(UNREACHABLE_CUSTOMER.formatted(net10));
        set("Due", "Customer", "'" + net10 + "'");
        await("return String(Alpine.$data(document.getElementById('f_Due')).followsDue.failed);", "true", "the lookup failed");
        assertFollowed("Due", "follows|2026-04-09|2026-04-09", "the form could not read the days of the new customer");
        Selenide.executeJavaScript("window.reachable();");
        save();
        assertStored(invoice, "Customer", net10);
        assertStored(invoice, "Due", "2026-03-20");
    }

    @Test
    void the_first_lookup_failing_does_not_make_a_computed_date_the_users_own() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int net10 = create("/customer/CustomerController", Map.of("Name", "Net ten", "DueDays", 10));
        int invoice = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10"));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/create");
        assertFollowed("Due", "follows||", "a new invoice has no due date yet");
        Selenide.executeJavaScript(UNREACHABLE_CUSTOMER.formatted(net30) + "location.hash = '#/Invoice/" + invoice + "/edit';");
        await("var input = document.getElementById('f_Due'); return input ? String(Alpine.$data(input).followsDue?.failed) : 'none';",
                "true", "the first lookup failed");
        set("Due", "Customer", "'" + net10 + "'");
        awaitLookups();
        assertFollowed("Due", "follows||2026-04-09", "the first answer is for another customer: it cannot tell whose the date is");
        save();
        assertStored(invoice, "Due", "2026-03-20");
        assertFollowed("Due", "follows|2026-03-20|2026-03-20", "the header is read again, and its date is the computed one");
    }

    @Test
    void an_input_changed_before_the_first_lookup_answers_moves_a_computed_date() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int computed = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10"));
        int own = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10", "Due", "2026-03-15"));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/create");
        assertFollowed("Due", "follows||", "a new invoice has no due date yet");
        Selenide.executeJavaScript(SLOW_LOOKUPS);
        changeIssueDateOnceLoaded(computed);
        awaitUndecided();
        save();
        assertStored(computed, "Due", "2026-05-01");
        assertFollowed("Due", "follows|2026-05-01|2026-05-01", "the form shows the date the server computed");
        changeIssueDateOnceLoaded(own);
        awaitUndecided();
        save();
        assertStored(own, "IssuedOn", "2026-04-01");
        assertStored(own, "Due", "2026-03-15");
        assertFollowed("Due", "own|2026-05-01|2026-03-15", "the stored date is the user's own");
    }

    /**
     * The page asks for the days only once the lines have arrived, and a save does not wait for them.
     */
    @Test
    void a_save_before_the_lines_arrive_leaves_the_date_to_the_server() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int computed = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10"));
        int own = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10", "Due", "2026-03-15"));
        ide.openHomePage();
        moveAndSaveBeforeTheLinesArrive(computed);
        assertStored(computed, "IssuedOn", "2026-04-01");
        assertStored(computed, "Due", "2026-05-01");
        assertFollowed("Due", "follows|2026-05-01|2026-05-01", "the form shows the date the server computed");
        awaitSaved();
        moveAndSaveBeforeTheLinesArrive(own);
        assertStored(own, "IssuedOn", "2026-04-01");
        assertStored(own, "Due", "2026-03-15");
    }

    /** The page of the invoice knows nothing of its due date yet - nor of the one opened before it. */
    private void moveAndSaveBeforeTheLinesArrive(int invoice) {
        browser.openPath(APP + "/Reminder/create");
        assertFollowed("NextOn", "follows||", "the application is loaded");
        Selenide.executeJavaScript(SLOW_LOOKUPS + "location.hash = '#/Invoice/" + invoice + "/edit';");
        await("""
                var input = document.getElementById('f_Due');
                var page = input && Alpine.$data(input);
                if (!page || String(page.id) !== '%d' || page.state !== 'ready') return 'loading';
                if (page.itemsState !== 'loading' || page.followsDue) return 'too late';
                page.form.IssuedOn = '2026-04-01';
                page.save();
                return 'saved';
                """.formatted(invoice), "saved", "the invoice is loaded, its lines are not");
    }

    @Test
    void a_due_date_a_create_page_was_opened_with_is_sent_when_the_days_cannot_be_read() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int invoice = create("/invoice/InvoiceController", Map.of("Customer", net30)) + 1;
        int notice = create("/notice/NoticeController", Map.of("Customer", net30, "ServedOn", "2026-03-01")) + 1;
        ide.openHomePage();
        openPrefilled("Invoice", "Due", net30, "IssuedOn");
        save();
        assertStored(invoice, "IssuedOn", "2026-03-01");
        assertStored(invoice, "Due", "2026-06-01");
        awaitSaved();

        openPrefilled("Notice", "EndsOn", net30, "ServedOn");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_EndsOn')).save();");
        assertStored("/notice/NoticeController/" + notice, "EndsOn", "2026-06-01");
    }

    private void openPrefilled(String entity, String property, int customer, String date) {
        browser.openPath(APP + "/Reminder/create");
        assertFollowed("NextOn", "follows||", "the application is loaded");
        Selenide.executeJavaScript(UNREACHABLE_CUSTOMER.formatted(customer) + "location.hash = '#/" + entity + "/create?Customer="
                + customer + "&" + date + "=2026-03-01&" + property + "=2026-06-01';");
        await("var input = document.getElementById('f_" + property + "'); var follows = input && Alpine.$data(input).follows" + property
                + "; return String(!!follows && follows.failed);", "true", "the days could not be read");
    }

    @Test
    void a_date_a_create_page_computed_is_left_to_the_server_when_the_next_days_cannot_be_read() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int net10 = create("/customer/CustomerController", Map.of("Name", "Net ten", "DueDays", 10));
        int invoice = create("/invoice/InvoiceController", Map.of("Customer", net30)) + 1;
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/create");
        type("IssuedOn", "2026-03-10");
        set("Due", "Customer", "'" + net30 + "'");
        assertFollowed("Due", "follows|2026-04-09|2026-04-09", "the date the page computed");
        Selenide.executeJavaScript(UNREACHABLE_CUSTOMER.formatted(net10));
        set("Due", "Customer", "'" + net10 + "'");
        awaitUndecided();
        save();
        assertStored(invoice, "Due", "2026-03-20");
    }

    /** A caller the days are withheld from reads none, which is not the same as there being none. */
    @Test
    void a_stored_date_whose_days_the_page_cannot_see_is_left_to_the_server() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int computed = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10"));
        int own = create("/invoice/InvoiceController", Map.of("Customer", net30, "IssuedOn", "2026-03-10", "Due", "2026-03-15"));
        ide.openHomePage();
        moveWithoutSeeingTheDays(computed, net30, "2026-04-09");
        assertStored(computed, "Due", "2026-05-01");
        awaitSaved();
        moveWithoutSeeingTheDays(own, net30, "2026-03-15");
        assertStored(own, "Due", "2026-03-15");
    }

    private void moveWithoutSeeingTheDays(int invoice, int customer, String stored) {
        browser.openPath(APP + "/Reminder/create");
        assertFollowed("NextOn", "follows||", "the application is loaded");
        Selenide.executeJavaScript(WITHHELD_DAYS.formatted(customer) + "location.hash = '#/Invoice/" + invoice + "/edit';");
        assertFollowed("Due", "follows||" + stored, "the page sees no days, and keeps the stored date on screen");
        awaitLookups();
        set("Due", "IssuedOn", "'2026-04-01'");
        awaitLookups();
        assertFollowed("Due", "follows||" + stored, "there is still nothing to compute one from");
        save();
        assertStored(invoice, "IssuedOn", "2026-04-01");
    }

    /**
     * The next record gets a page of its own: an answer still on its way belongs to the one left
     * behind.
     */
    @Test
    void a_late_answer_for_the_previous_record_changes_nothing_on_the_next() {
        generateAndPublish();
        int net30 = create("/customer/CustomerController", Map.of("Name", "Net thirty", "DueDays", 30));
        int net10 = create("/customer/CustomerController", Map.of("Name", "Net ten", "DueDays", 10));
        int previous = create("/invoice/InvoiceController", Map.of("Customer", net10, "IssuedOn", "2026-03-10"));
        int next = create("/invoice/InvoiceController", Map.of("Customer", net10, "IssuedOn", "2026-05-10"));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/" + previous + "/edit");
        assertFollowed("Due", "follows|2026-03-20|2026-03-20", "the stored due date is the computed one");
        Selenide.executeJavaScript(SLOW_CUSTOMER.formatted(net30));
        set("Due", "Customer", "'" + net30 + "'");
        Selenide.executeJavaScript("""
                var page = Alpine.$data(document.getElementById('f_Due'));
                page.markPristine();
                window.previousForm = page.form;
                window.previousState = page.followsDue;
                location.hash = '#/Invoice/%d/edit';
                """.formatted(next));
        assertFollowed("Due", "follows|2026-05-20|2026-05-20", "the next invoice is on screen before the answer");
        await("""
                var page = Alpine.$data(document.getElementById('f_Due'));
                return (page.form === window.previousForm) + '|' + (page.followsDue === window.previousState);
                """, "false|false", "the next invoice shares nothing with the previous one");
        Selenide.sleep(6_000);
        assertFollowed("Due", "follows|2026-05-20|2026-05-20", "the answer was for the invoice left behind");
        await("return String(Alpine.$data(document.getElementById('f_Due')).isDirty());", "false", "nothing to save");
    }

    /**
     * A row is stored before its document has read it again, and until then the page holds unsaved
     * changes: leaving it would stop at the unsaved-changes guard.
     */
    private static void awaitSaved() {
        await("""
                var input = document.getElementById('f_Due');
                var page = input && Alpine.$data(input);
                return String(!!page && page.state === 'ready' && !page.isDirty());
                """, "true", "the document is read again after the save");
    }

    private static void awaitUndecided() {
        await("return String(Alpine.$data(document.getElementById('f_Due')).followsDue?.failed);", "true", "left to the server");
    }

    /** A document stays open after a save: what the server stored is not a date of the user's. */
    @Test
    void a_document_header_saved_twice_follows_twice_without_a_lookup() {
        generateAndPublish();
        int net10 = create("/customer/CustomerController", Map.of("Name", "Net ten", "DueDays", 10));
        int invoice = create("/invoice/InvoiceController", Map.of("Customer", net10, "IssuedOn", "2026-03-10"));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/" + invoice + "/edit");
        assertFollowed("Due", "follows|2026-03-20|2026-03-20", "the stored due date is the computed one");
        Selenide.executeJavaScript(UNREACHABLE_CUSTOMER.formatted(net10));
        set("Due", "IssuedOn", "'2026-04-10'");
        save();
        assertStored(invoice, "Due", "2026-04-20");
        assertFollowed("Due", "follows|2026-04-20|2026-04-20", "the date the server computed");
        awaitLookups();
        set("Due", "IssuedOn", "'2026-05-10'");
        save();
        assertStored(invoice, "Due", "2026-05-20");
        assertFollowed("Due", "follows|2026-05-20|2026-05-20", "the date the server computed next");
        awaitLookups();

        // A date entered on the same page is still the user's.
        set("Due", "Due", "'2026-06-01'");
        save();
        assertStored(invoice, "Due", "2026-06-01");
        awaitLookups();
        set("Due", "IssuedOn", "'2026-06-10'");
        save();
        assertStored(invoice, "IssuedOn", "2026-06-10");
        assertStored(invoice, "Due", "2026-06-01");
    }

    /**
     * Every line action re-reads the header: a date that has inputs by now is not filled in by that.
     */
    @Test
    void a_document_header_read_again_is_left_as_it_is_stored() {
        generateAndPublish();
        int customer = create("/customer/CustomerController", Map.of("Name", "No terms yet"));
        int invoice = create("/invoice/InvoiceController", Map.of("Customer", customer, "IssuedOn", "2026-03-10"));
        assertStored(invoice, "Due", null);
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("Id", customer, "Name", "Net ten", "DueDays", 10))
                                                 .when()
                                                 .put(API + "/customer/CustomerController/" + customer)
                                                 .then()
                                                 .statusCode(200));
        ide.openHomePage();
        browser.openPath(APP + "/Invoice/" + invoice + "/edit");
        assertFollowed("Due", "follows|2026-03-20|2026-03-20", "the days agreed since the invoice was saved");

        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Due')).loadHeader();");
        awaitLookups();
        assertFollowed("Due", "follows||", "the header as it is stored");
        await("return String(Alpine.$data(document.getElementById('f_Due')).isDirty());", "false", "nothing to save");

        set("Due", "IssuedOn", "'2026-03-11'");
        assertFollowed("Due", "follows|2026-03-21|2026-03-21", "it follows the next change");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Due')).markPristine();");
    }

    @Test
    void a_refused_required_date_is_shown_as_it_was_sent_and_can_be_entered_again() {
        generateAndPublish();
        int net10 = create("/customer/CustomerController", Map.of("Name", "Net ten", "DueDays", 10));
        int none = create("/customer/CustomerController", Map.of("Name", "No terms"));
        int notice = create("/notice/NoticeController", Map.of("Customer", net10, "ServedOn", "2026-03-10"));
        openWithoutLookups("Notice", notice, "EndsOn", "2026-03-20", net10, none);
        set("EndsOn", "Customer", "'" + none + "'");
        awaitLookups();
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_EndsOn')).save();");
        assertFollowed("EndsOn", "follows||", "the server found no days, and the form shows no date");
        assertEquals("The 'Ends On' property is required",
                Selenide.executeJavaScript("return Alpine.$data(document.getElementById('f_EndsOn')).errors.EndsOn;"));

        set("EndsOn", "EndsOn", "'2026-03-20'");
        assertFollowed("EndsOn", "own||2026-03-20", "the date entered again is the user's own");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_EndsOn')).save();");
        assertStored("/notice/NoticeController/" + notice, "Customer", none);
        assertStored("/notice/NoticeController/" + notice, "EndsOn", "2026-03-20");
    }

    /** Whoever may not read the customer cannot compute the date, so the form must not ask for one. */
    @Test
    void a_required_date_the_form_cannot_compute_does_not_keep_a_corrected_save_back() {
        generateAndPublish();
        int net10 = create("/customer/CustomerController", Map.of("Name", "Net ten", "DueDays", 10));
        int none = create("/customer/CustomerController", Map.of("Name", "No terms"));
        int notice = create("/notice/NoticeController", Map.of("Customer", net10, "ServedOn", "2026-03-10"));
        openWithoutLookups("Notice", notice, "EndsOn", "2026-03-20", net10, none);
        set("EndsOn", "Customer", "'" + none + "'");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_EndsOn')).save();");
        assertFollowed("EndsOn", "follows||", "the server found no days, and the form shows no date");
        set("EndsOn", "Customer", "'" + net10 + "'");
        set("EndsOn", "ServedOn", "'2026-04-10'");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_EndsOn')).save();");
        assertStored("/notice/NoticeController/" + notice, "EndsOn", "2026-04-20");
    }

    /** Opens a stored record, and from then on lets the reads of the given customers fail. */
    private void openWithoutLookups(String entity, int id, String property, String computed, int... customers) {
        ide.openHomePage();
        browser.openPath(APP + "/" + entity + "/" + id + "/edit");
        assertFollowed(property, "follows|" + computed + "|" + computed, "the stored date is the computed one");
        for (int customer : customers) {
            Selenide.executeJavaScript(UNREACHABLE_CUSTOMER.formatted(customer));
        }
    }

    /**
     * Leaves the page time to act on an answer that must change nothing, which no poll can wait for.
     */
    private static void awaitLookups() {
        Selenide.sleep(2_000);
    }

    /** Opens a stored invoice and moves its issue date while the first lookup is still running. */
    private static void changeIssueDateOnceLoaded(int invoice) {
        Selenide.executeJavaScript("location.hash = '#/Invoice/" + invoice + "/edit';");
        await("""
                var input = document.getElementById('f_Due');
                var page = input && Alpine.$data(input);
                if (!page || String(page.id) !== '%d' || page.state !== 'ready') return 'loading';
                if (page.itemsState !== 'loading') return 'too late';
                page.form.IssuedOn = '2026-04-01';
                return 'changed';
                """.formatted(invoice), "changed", "the invoice is loaded");
    }

    private static void save() {
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Due')).save();");
    }

    private void assertStored(int invoice, String property, Object expected) {
        assertStored("/invoice/InvoiceController/" + invoice, property, expected);
    }

    private void assertStored(String path, String property, Object expected) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + path)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(property, equalTo(expected)),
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
        await(FOLLOWED.formatted(property), expected, message);
    }

    private static void await(String script, String expected, String message) {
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

    /**
     * Once for the class: the tests use rows of their own, and a publish takes most of a test's time.
     */
    private void generateAndPublish() {
        if (published) {
            return;
        }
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
        published = true;
    }
}
