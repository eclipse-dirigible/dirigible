/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * #9709: an update that leaves out a date with {@code follows: addDays(<date>, <days>)}, or sends
 * it empty, computes it again when one of its inputs changed - unless the stored date is the user's
 * own, which is one that differs from what the stored inputs give. The rule a to-one with
 * {@code follows:} keeps (#9634).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentDateFollowsUpdateIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "datefollowsupdate";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String CUSTOMERS = API + "/customer/CustomerController";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String REMINDERS = API + "/reminder/ReminderController";
    private static final String NOTICES = API + "/notice/NoticeController";
    private static final String HOLDS = API + "/hold/HoldController";
    private static final String PLANS = API + "/plan/PlanController";
    private static final String OFFERS = API + "/offer/OfferController";
    private static final String EXPENSES = API + "/expense/ExpenseController";
    private static final String MY_EXPENSES = API + "/expense/ExpenseMyController";
    private static final String SYSTEM_WRITES = "/services/java/" + PROJECT + "/custom/api/SystemWrites";
    private static final String CLERK = "date-follows-it-clerk";
    private static final String PASSWORD = "date-follows-it-password";
    private static final long TIMEOUT_SECONDS = 90;

    /**
     * The dunning date is declared before the due date it follows: the order is the server's to find.
     */
    private static final String INTENT_YAML = """
            name: datefollowsupdate
            description: a followed date follows its changed inputs, a user's own date stays

            entities:
              - name: Customer
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: code,    type: string, length: 20 }
                  - { name: dueDays, type: integer }
              - name: Invoice
                fields:
                  - { name: id,           type: integer, primaryKey: true, generated: true }
                  - { name: date,         type: date }
                  - { name: dunning,      type: date, follows: "addDays(due, dunningDays)" }
                  - { name: dunningDays,  type: integer, defaultValue: 5 }
                  - { name: due,          type: date, follows: "addDays(date, Customer.dueDays)" }
                  - { name: customerCode, type: string, length: 20 }
                  - { name: note,         type: string, length: 60 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer, follows: "lookup(code, customerCode)" }
              - name: Reminder
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: sentOn,    type: date }
                  - { name: graceDays, type: integer }
                  - { name: nextOn,    type: date, follows: "addDays(sentOn, graceDays)" }
              - name: Notice
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: servedOn, type: date }
                  - { name: days,    type: integer }
                  - { name: endsOn,  type: date, required: true, follows: "addDays(servedOn, days)" }
              - name: Hold
                fields:
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: placedOn,   type: date, readOnly: true, defaultValue: now }
                  - { name: days,       type: integer }
                  - { name: releasedOn, type: date, follows: "addDays(placedOn, days)" }
                  - { name: ownerCode,  type: string, length: 20, readOnly: true, defaultValue: OWNER }
                relations:
                  - { name: Owner, kind: manyToOne, to: Customer, follows: "lookup(code, ownerCode)" }
              - name: Plan
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: date,   type: date }
                  - { name: visits, type: integer }
                  - { name: days,   type: integer, calculatedOnCreate: "Visits * 2", calculatedOnUpdate: "Visits * 2" }
                  - { name: endsOn, type: date, follows: "addDays(date, days)" }
              - name: Offer
                fields:
                  - { name: id,           type: integer, primaryKey: true, generated: true }
                  - { name: date,         type: date }
                  - { name: customerCode, type: string, length: 20, normalize: upper }
                  - { name: validTo,      type: date, follows: "addDays(date, Customer.dueDays)" }
                  - { name: closesOn,     type: date }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer, follows: "lookup(code, customerCode)" }
                checks:
                  - { kind: compare, field: validTo, op: le, than: closesOn, message: "The offer closes before it ends" }
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 60, unique: true }
              - name: Expense
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: date,     type: date }
                  - { name: days,     type: integer }
                  - { name: due,      type: date, sensitive: true, follows: "addDays(date, days)" }
                  - { name: reviewOn, type: date, visibleTo: [ExpenseReviewer], follows: "addDays(date, days)" }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }

            tools:
              - name: move_invoice
                description: Moves an invoice to another date.
                update: Invoice
                fields: [date]

            permissions:
              - { role: ExpenseClerk, can: [Expense:write] }
              - { role: ExpenseReviewer, can: [Expense:write] }
            """;

    /**
     * Moves an invoice through the repository's system write, the due date left out, and reads the
     * dates of an expense that the callers of its controllers may not see.
     */
    private static final String SYSTEM_WRITES_JAVA = """
            package custom.api;

            import java.time.LocalDate;
            import java.util.Map;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.http.Body;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.Post;

            import gen.datefollowsupdate.data.expense.ExpenseEntity;
            import gen.datefollowsupdate.data.expense.ExpenseRepository;
            import gen.datefollowsupdate.data.invoice.InvoiceEntity;
            import gen.datefollowsupdate.data.invoice.InvoiceRepository;

            @Controller
            @Component
            public class SystemWrites {

                private final InvoiceRepository invoices;
                private final ExpenseRepository expenses;

                public SystemWrites(InvoiceRepository invoices, ExpenseRepository expenses) {
                    this.invoices = invoices;
                    this.expenses = expenses;
                }

                @Get("/expenses/{id}")
                public Map<String, Object> expense(@PathParam("id") Integer id) {
                    ExpenseEntity expense = expenses.findById(id);
                    return Map.of("Dates", expense.Due + "|" + expense.ReviewOn);
                }

                @Post("/invoices/{id}/date")
                public Map<String, Object> move(@PathParam("id") Integer id, @Body Map<String, Object> body) {
                    InvoiceEntity invoice = invoices.findById(id);
                    invoice.Date = LocalDate.parse((String) body.get("Date"));
                    invoice.Due = null;
                    return Map.of("Id", invoices.updateWithoutEvent(invoice).Id);
                }
            }
            """;

    private static boolean deployed;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private SecurityUtil securityUtil;

    private String tenCode;
    private int ten;
    private int thirty;

    /**
     * Once for the class: the tests use rows of their own, and a publish takes most of a test's time.
     */
    @BeforeEach
    void deploy() {
        if (!deployed) {
            deployProject();
            // The controllers answer a moment after the publish; from then on the first answer counts.
            restAssuredExecutor.execute(() -> given().when()
                                                     .get(CUSTOMERS)
                                                     .then()
                                                     .statusCode(200),
                    TIMEOUT_SECONDS);
            deployed = true;
        }
        // The rows outlive a test, and a code two customers share gives none of them.
        tenCode = UUID.randomUUID()
                      .toString()
                      .substring(0, 18);
        ten = create(CUSTOMERS, "{\"Code\":\"" + tenCode + "\",\"DueDays\":10}");
        thirty = create(CUSTOMERS, "{\"Code\":\"" + tenCode + "+\",\"DueDays\":30}");
    }

    @Test
    void a_followed_date_follows_the_changed_date() {
        int invoice = create(INVOICES, "{\"Date\":\"2026-03-01\",\"Customer\":" + ten + "}");
        assertDate(INVOICES, invoice, "Due", "2026-03-11");

        // Left out, as a caller that knows nothing of it does; then sent empty, as a form does.
        update(INVOICES, invoice, "\"Date\":\"2026-04-01\",\"Customer\":" + ten);
        assertDate(INVOICES, invoice, "Due", "2026-04-11");
        update(INVOICES, invoice, "\"Date\":\"2026-05-01\",\"Due\":null,\"Customer\":" + ten);
        assertDate(INVOICES, invoice, "Due", "2026-05-11");
    }

    @Test
    void a_date_that_follows_another_following_date_moves_with_it() {
        int invoice = create(INVOICES, "{\"Date\":\"2026-03-01\",\"Customer\":" + ten + "}");
        assertInvoice(invoice, "2026-03-11", "2026-03-16");
        update(INVOICES, invoice, "\"Date\":\"2026-04-01\",\"Customer\":" + ten);
        assertInvoice(invoice, "2026-04-11", "2026-04-16");
    }

    @Test
    void the_users_own_date_is_kept_and_a_sent_one_always_honoured() {
        int invoice = create(INVOICES, "{\"Date\":\"2026-03-01\",\"Due\":\"2026-03-20\",\"Customer\":" + ten + "}");
        assertInvoice(invoice, "2026-03-20", "2026-03-25");

        update(INVOICES, invoice, "\"Date\":\"2026-04-01\",\"Customer\":" + ten);
        assertInvoice(invoice, "2026-03-20", "2026-03-25");
        update(INVOICES, invoice, "\"Date\":\"2026-04-01\",\"Customer\":" + thirty);
        assertInvoice(invoice, "2026-03-20", "2026-03-25");

        // Sent with a changed date: taken - the stored date and the date the row held before included.
        update(INVOICES, invoice, "\"Date\":\"2026-05-01\",\"Due\":\"2026-05-02\",\"Customer\":" + thirty);
        assertInvoice(invoice, "2026-05-02", "2026-05-07");
        update(INVOICES, invoice, "\"Date\":\"2026-06-01\",\"Due\":\"2026-05-02\",\"Customer\":" + thirty);
        assertInvoice(invoice, "2026-05-02", "2026-05-07");
        // One that is what the inputs give counts as computed.
        update(INVOICES, invoice, "\"Date\":\"2026-06-01\",\"Due\":\"2026-07-01\",\"Customer\":" + thirty);
        update(INVOICES, invoice, "\"Date\":\"2026-06-02\",\"Customer\":" + thirty);
        assertInvoice(invoice, "2026-07-02", "2026-07-07");
    }

    @Test
    void a_followed_date_follows_changed_days_and_an_emptied_input_empties_it() {
        int reminder = create(REMINDERS, "{\"SentOn\":\"2028-02-25\",\"GraceDays\":7}");
        assertDate(REMINDERS, reminder, "NextOn", "2028-03-03");
        update(REMINDERS, reminder, "\"SentOn\":\"2028-02-25\",\"GraceDays\":7");
        assertDate(REMINDERS, reminder, "NextOn", "2028-03-03");
        update(REMINDERS, reminder, "\"SentOn\":\"2028-02-25\",\"GraceDays\":8");
        assertDate(REMINDERS, reminder, "NextOn", "2028-03-04");

        update(REMINDERS, reminder, "\"SentOn\":\"2028-02-25\",\"GraceDays\":null");
        assertDate(REMINDERS, reminder, "NextOn", null);
        update(REMINDERS, reminder, "\"SentOn\":\"2028-02-25\",\"GraceDays\":7");
        assertDate(REMINDERS, reminder, "NextOn", "2028-03-03");
        // An ordinary field an update leaves out is written empty, as one the form emptied is.
        update(REMINDERS, reminder, "\"GraceDays\":7");
        assertDate(REMINDERS, reminder, "NextOn", null);

        // A date of the user's own needs no inputs.
        int own = create(REMINDERS, "{\"SentOn\":\"2028-02-25\",\"GraceDays\":7,\"NextOn\":\"2028-02-26\"}");
        update(REMINDERS, own, "\"GraceDays\":7");
        assertDate(REMINDERS, own, "NextOn", "2028-02-26");
    }

    @Test
    void days_read_through_a_relation_follow_the_relation_and_not_a_later_change_of_the_related_record() {
        int invoice = create(INVOICES, "{\"Date\":\"2026-03-01\",\"Customer\":" + ten + "}");
        update(INVOICES, invoice, "\"Date\":\"2026-03-01\",\"Customer\":" + thirty);
        assertInvoice(invoice, "2026-03-31", "2026-04-05");

        // Other terms agreed with the customer do not reach an invoice whose own inputs stay.
        update(CUSTOMERS, thirty, "\"DueDays\":60");
        update(INVOICES, invoice, "\"Date\":\"2026-03-01\",\"Note\":\"checked\",\"Customer\":" + thirty);
        assertInvoice(invoice, "2026-03-31", "2026-04-05");
        // The stored inputs give another date by now, so the stored one reads as the user's own.
        update(INVOICES, invoice, "\"Date\":\"2026-04-01\",\"Customer\":" + thirty);
        assertInvoice(invoice, "2026-03-31", "2026-04-05");
        // One that is what the terms give today follows on.
        int followed = create(INVOICES, "{\"Date\":\"2026-03-01\",\"Customer\":" + thirty + "}");
        update(INVOICES, followed, "\"Date\":\"2026-03-02\",\"Customer\":" + thirty);
        assertInvoice(followed, "2026-05-01", "2026-05-06");
    }

    @Test
    void a_date_follows_a_relation_that_follows_itself() {
        int invoice = create(INVOICES, "{\"Date\":\"2026-03-01\",\"CustomerCode\":\"" + tenCode + "\"}");
        assertDate(INVOICES, invoice, "Due", "2026-03-11");
        update(INVOICES, invoice, "\"Date\":\"2026-03-01\",\"CustomerCode\":\"" + tenCode + "+\"");
        assertDate(INVOICES, invoice, "Due", "2026-03-31");
        update(INVOICES, invoice, "\"Date\":\"2026-03-01\",\"CustomerCode\":\"nobody\"");
        assertInvoice(invoice, null, null);
    }

    @Test
    void a_required_date_that_would_become_empty_is_refused_and_nothing_is_stored() {
        int notice = create(NOTICES, "{\"ServedOn\":\"2026-03-01\",\"Days\":10}");
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + notice + ",\"Days\":10}")
                                                 .when()
                                                 .put(NOTICES + "/" + notice)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("field", equalTo("EndsOn"))
                                                 .body("messageKey", endsWith(".checks.fieldRequired")));
        assertDate(NOTICES, notice, "ServedOn", "2026-03-01");
        assertDate(NOTICES, notice, "EndsOn", "2026-03-11");
    }

    @Test
    void an_input_the_platform_keeps_is_not_changed_by_leaving_it_out() {
        int owner = create(CUSTOMERS, "{\"Code\":\"OWNER\",\"DueDays\":10}");
        int hold = create(HOLDS, "{\"Days\":10}");
        LocalDate placedOn = LocalDate.parse(date(HOLDS, hold, "PlacedOn"));
        assertDate(HOLDS, hold, "ReleasedOn", placedOn.plusDays(10)
                                                      .toString());
        assertEquals(owner, this.<Integer>read(HOLDS + "/" + hold, "Owner"));

        update(HOLDS, hold, "\"Days\":10");
        assertDate(HOLDS, hold, "ReleasedOn", placedOn.plusDays(10)
                                                      .toString());
        assertEquals(owner, this.<Integer>read(HOLDS + "/" + hold, "Owner"));
        // Nor by sending another value, which the update does not take.
        update(HOLDS, hold, "\"Days\":20,\"PlacedOn\":\"2020-01-01\"");
        assertDate(HOLDS, hold, "PlacedOn", placedOn.toString());
        assertDate(HOLDS, hold, "ReleasedOn", placedOn.plusDays(20)
                                                      .toString());
    }

    /**
     * Days the write itself calculates are computed after the date (#9800). Left out of the request
     * they are not known yet: a stored date is kept, and an empty one is not filled from the previous
     * days.
     */
    @Test
    void days_the_write_calculates_are_not_known_to_the_date() {
        int plan = create(PLANS, "{\"Date\":\"2026-03-01\",\"Visits\":5}");
        assertEquals(10, this.<Integer>read(PLANS + "/" + plan, "Days"));
        assertDate(PLANS, plan, "EndsOn", null);
        update(PLANS, plan, "\"Date\":\"2026-03-01\",\"Visits\":6");
        assertEquals(12, this.<Integer>read(PLANS + "/" + plan, "Days"));
        assertDate(PLANS, plan, "EndsOn", null);
        // Sent, they are known.
        update(PLANS, plan, "\"Date\":\"2026-03-01\",\"Visits\":6,\"Days\":12");
        assertDate(PLANS, plan, "EndsOn", "2026-03-13");
        update(PLANS, plan, "\"Date\":\"2026-03-01\",\"Visits\":7");
        assertEquals(14, this.<Integer>read(PLANS + "/" + plan, "Days"));
        assertDate(PLANS, plan, "EndsOn", "2026-03-13");
    }

    /** What a proposal of an update tool writes: a date it does not name was sent by nobody. */
    @Test
    void an_update_tool_leaves_a_date_it_does_not_name_to_the_write() {
        int followed = create(INVOICES, "{\"Date\":\"2026-03-01\",\"Customer\":" + ten + "}");
        int own = create(INVOICES, "{\"Date\":\"2026-03-01\",\"Due\":\"2026-03-20\",\"Customer\":" + ten + "}");
        for (int invoice : List.of(followed, own)) {
            restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                     .body("{\"Date\":\"2026-04-01\"}")
                                                     .when()
                                                     .put(INVOICES + "/tools/move_invoice/" + invoice)
                                                     .then()
                                                     .statusCode(200));
        }
        assertInvoice(followed, "2026-04-11", "2026-04-16");
        assertInvoice(own, "2026-03-20", "2026-03-25");
        assertEquals(ten, this.<Integer>read(INVOICES + "/" + followed, "Customer"));
    }

    @Test
    void the_checks_judge_the_date_that_is_stored() {
        String code = tenCode.toUpperCase(Locale.ROOT) + "-O";
        create(CUSTOMERS, "{\"Code\":\"" + code + "\",\"DueDays\":30}");
        int offer = create(OFFERS, "{\"Date\":\"2026-03-01\",\"ClosesOn\":\"2026-03-20\"}");
        assertDate(OFFERS, offer, "ValidTo", null);
        // The code is stored in upper case, finds the customer, and 30 days end after the offer closes.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + offer
                                                         + ",\"Date\":\"2026-03-01\",\"ClosesOn\":\"2026-03-20\",\"CustomerCode\":\""
                                                         + code.toLowerCase(Locale.ROOT) + "\"}")
                                                 .when()
                                                 .put(OFFERS + "/" + offer)
                                                 .then()
                                                 .statusCode(400));
        assertDate(OFFERS, offer, "ValidTo", null);
    }

    @Test
    void a_date_the_caller_may_not_write_follows_what_the_caller_changed() {
        // The clerk is no reviewer, and on the personal surface is not shown the due date either.
        securityUtil.ensureUserInDefaultTenant(CLERK, PASSWORD, "ExpenseClerk");
        int employee = create(API + "/employee/EmployeeController", "{\"Email\":\"" + CLERK + "\"}");
        int expense = create(EXPENSES, "{\"Employee\":" + employee + ",\"Date\":\"2026-03-01\",\"Days\":10}");
        assertExpense(expense, "2026-03-11", "2026-03-11");

        updateAsClerk(MY_EXPENSES, expense, "\"Date\":\"2026-04-01\",\"Days\":10");
        assertExpense(expense, "2026-04-11", "2026-04-11");
        updateAsClerk(MY_EXPENSES, expense, "\"Date\":\"2026-04-01\",\"Days\":10,\"Due\":\"2020-01-01\",\"ReviewOn\":\"2020-01-01\"");
        assertExpense(expense, "2026-04-11", "2026-04-11");

        // The clerk may set the due date on the other surface, but not the review date there either.
        updateAsClerk(EXPENSES, expense,
                "\"Employee\":" + employee + ",\"Date\":\"2026-05-01\",\"Days\":10,\"Due\":\"2026-05-05\",\"ReviewOn\":\"2020-01-01\"");
        assertExpense(expense, "2026-05-05", "2026-05-11");
        updateAsClerk(MY_EXPENSES, expense, "\"Date\":\"2026-06-01\",\"Days\":10");
        assertExpense(expense, "2026-05-05", "2026-06-11");

        // A review date the reviewer set is kept from the clerk's edits.
        update(EXPENSES, expense, "\"Employee\":" + employee + ",\"Date\":\"2026-06-01\",\"Days\":10,\"ReviewOn\":\"2026-06-30\"");
        updateAsClerk(MY_EXPENSES, expense, "\"Date\":\"2026-07-01\",\"Days\":10");
        updateAsClerk(EXPENSES, expense, "\"Employee\":" + employee + ",\"Date\":\"2026-08-01\",\"Days\":10");
        assertExpense(expense, "2026-05-05", "2026-06-30");
    }

    private void updateAsClerk(String controller, int id, String properties) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + id + "," + properties + "}")
                                                 .when()
                                                 .put(controller + "/" + id)
                                                 .then()
                                                 .statusCode(200),
                CLERK, PASSWORD);
    }

    private void assertExpense(int expense, String due, String reviewOn) {
        assertEquals(due + "|" + reviewOn, this.<String>read(SYSTEM_WRITES + "/expenses/" + expense, "Dates"), "due and review date");
    }

    @Test
    void a_system_write_keeps_the_stored_date() {
        int invoice = create(INVOICES, "{\"Date\":\"2026-03-01\",\"Customer\":" + ten + "}");
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-04-01\"}")
                                                 .when()
                                                 .post(SYSTEM_WRITES + "/invoices/" + invoice + "/date")
                                                 .then()
                                                 .statusCode(200));
        assertDate(INVOICES, invoice, "Date", "2026-04-01");
        assertDate(INVOICES, invoice, "Due", "2026-03-11");
    }

    private void assertInvoice(int invoice, String due, String dunning) {
        assertDate(INVOICES, invoice, "Due", due);
        assertDate(INVOICES, invoice, "Dunning", dunning);
    }

    private void assertDate(String controller, int id, String property, String expected) {
        assertEquals(expected, date(controller, id, property), property);
    }

    /** The calendar day a record holds for a date property, or {@code null} when it holds none. */
    private String date(String controller, int id, String property) {
        String value = read(controller + "/" + id, property);
        return value == null ? null : value.substring(0, 10);
    }

    private <T> T read(String url, String property) {
        AtomicReference<T> value = new AtomicReference<>();
        restAssuredExecutor.execute(() -> value.set(given().when()
                                                           .get(url)
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .<T>path(property)));
        return value.get();
    }

    private int create(String url, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(url)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")));
        return id.get();
    }

    private void update(String controller, int id, String properties) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + id + "," + properties + "}")
                                                 .when()
                                                 .put(controller + "/" + id)
                                                 .then()
                                                 .statusCode(200));
    }

    private void deployProject() {
        writeProject();
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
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

    private void writeProject() {
        write("/app.intent", INTENT_YAML);
        write("/custom/api/SystemWrites.java", SYSTEM_WRITES_JAVA);
    }

    private void write(String file, String text) {
        byte[] content = text.getBytes(StandardCharsets.UTF_8);
        IResource existing = repository.getResource(PROJECT_PATH + file);
        if (existing.exists()) {
            existing.setContent(content);
        } else {
            repository.createResource(PROJECT_PATH + file, content);
        }
    }
}
