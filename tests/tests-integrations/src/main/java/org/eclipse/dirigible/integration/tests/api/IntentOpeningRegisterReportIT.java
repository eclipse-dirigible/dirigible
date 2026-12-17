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
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.config.JsonConfig;
import io.restassured.config.RestAssuredConfig;
import io.restassured.path.json.config.JsonPathConfig.NumberReturnType;

/**
 * A trial balance and a balance sheet over a {@code union:} of the posted lines and an
 * opening-balance register marked {@code opening: true} (dirigible #9472), generated, published and
 * READ over HTTP on the database the suite runs on: a window starting on 1 January reads the
 * register in its Opening columns and not as period, a later window reads it as opening too, the
 * previous year's window never reaches it, and opening + period = closing for every row.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentOpeningRegisterReportIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "openreg";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String REPORTS = "/services/java/" + PROJECT + "/gen/";
    private static final String TRIAL_BALANCE = REPORTS + "trialbalance/api/reports/TrialBalanceController";
    private static final String BALANCE_SHEET = REPORTS + "balancesheet/api/reports/BalanceSheetController";
    private static final long TIMEOUT_SECONDS = 90;
    private static final RestAssuredConfig EXACT = RestAssuredConfig.config()
                                                                    .jsonConfig(JsonConfig.jsonConfig()
                                                                                          .numberReturnType(NumberReturnType.BIG_DECIMAL));

    private static final String INTENT = """
            name: openreg
            description: an opening register member opens the books for a window starting on 1 January

            entities:
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true, length: 20 }
              - name: JournalEntry
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date }
              - name: JournalEntryItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: JournalEntry, kind: manyToOne, to: JournalEntry }
                  - { name: Account, kind: manyToOne, to: Account, required: true }
              - name: OpeningBalance
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: year,   type: integer }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, required: true }

            reports:
              - name: TrialBalance
                kind: balance
                union:
                  - { source: JournalEntryItem, date: JournalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: Account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: Account } }
                dimensions: [account.code]
              - name: BalanceSheet
                kind: statement
                union:
                  - { source: JournalEntryItem, date: JournalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: Account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: Account } }
                account: account.code
                lines:
                  - { code: A, label: Receivables, accounts: "41*", measure: closingNetDebit }
                  - { code: B, label: Opening receivables, accounts: "41*", measure: openingNetDebit }
            """;

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void the_register_opens_the_books_of_a_window_starting_on_the_first_of_january() {
        generateAndPublish();
        int receivables = createRecord(API + "/account/AccountController", "{\"Code\":\"4110\"}");
        int sales = createRecord(API + "/account/AccountController", "{\"Code\":\"5010\"}");
        int old = createRecord(API + "/journalentry/JournalEntryController", "{\"EntryDate\":\"2025-12-31\"}");
        int march = createRecord(API + "/journalentry/JournalEntryController", "{\"EntryDate\":\"2026-03-15\"}");
        String items = API + "/journalentryitem/JournalEntryItemController";
        createRecord(items, "{\"JournalEntry\":" + old + ",\"Account\":" + receivables + ",\"Debit\":30}");
        createRecord(items, "{\"JournalEntry\":" + march + ",\"Account\":" + receivables + ",\"Debit\":500}");
        createRecord(items, "{\"JournalEntry\":" + march + ",\"Account\":" + sales + ",\"Credit\":200}");
        String register = API + "/openingbalance/OpeningBalanceController";
        createRecord(register, "{\"Year\":2026,\"Account\":" + receivables + ",\"Debit\":1000}");
        createRecord(register, "{\"Year\":2026,\"Account\":" + sales + ",\"Credit\":400}");
        createRecord(register, "{\"Year\":2027,\"Account\":" + receivables + ",\"Debit\":9999}");

        // The year-to-date window: the register is opening, the period is the March line only.
        Map<String, Map<String, Object>> january = rows(TRIAL_BALANCE, "2026-01-01", "2026-12-31");
        assertAmount("1030", january.get("4110"), "Opening Debit");
        assertAmount("500", january.get("4110"), "Debit");
        assertAmount("1530", january.get("4110"), "Closing Debit");
        assertAmount("400", january.get("5010"), "Opening Credit");
        assertAmount("200", january.get("5010"), "Credit");
        assertOpeningPlusPeriodIsClosing(january);

        // A window starting later in the year reads the register as opening as well.
        Map<String, Map<String, Object>> february = rows(TRIAL_BALANCE, "2026-02-01", "2026-12-31");
        assertAmount("1030", february.get("4110"), "Opening Debit");
        assertAmount("500", february.get("4110"), "Debit");
        assertOpeningPlusPeriodIsClosing(february);

        // The previous year's window never reaches the 2026 register.
        Map<String, Map<String, Object>> previous = rows(TRIAL_BALANCE, "2025-01-01", "2025-12-31");
        assertAmount("0", previous.get("4110"), "Opening Debit");
        assertAmount("30", previous.get("4110"), "Debit");
        assertAmount("30", previous.get("4110"), "Closing Debit");
        assertOpeningPlusPeriodIsClosing(previous);

        // The statement reads the same windows.
        Map<String, Map<String, Object>> sheet = rows(BALANCE_SHEET, "2026-01-01", "2026-12-31", "Code");
        assertAmount("1530", sheet.get("A"), "Amount");
        assertAmount("1030", sheet.get("B"), "Amount");
    }

    private Map<String, Map<String, Object>> rows(String report, String from, String to) {
        return rows(report, from, to, "Account Code");
    }

    private Map<String, Map<String, Object>> rows(String report, String from, String to, String key) {
        AtomicReference<List<Map<String, Object>>> rows = new AtomicReference<>();
        restAssuredExecutor.execute(() -> rows.set(given().config(EXACT)
                                                          .queryParam("fromDate", from)
                                                          .queryParam("toDate", to)
                                                          .when()
                                                          .get(report)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("$")),
                TIMEOUT_SECONDS);
        Map<String, Map<String, Object>> byKey = new java.util.LinkedHashMap<>();
        for (Map<String, Object> row : rows.get()) {
            byKey.put(String.valueOf(row.get(key)), row);
        }
        return byKey;
    }

    private static void assertAmount(String expected, Map<String, Object> row, String column) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(String.valueOf(row.get(column)))),
                column + " of " + row + " should be " + expected);
    }

    private static void assertOpeningPlusPeriodIsClosing(Map<String, Map<String, Object>> rows) {
        for (Map<String, Object> row : rows.values()) {
            for (String side : List.of("Debit", "Credit")) {
                BigDecimal opening = new BigDecimal(String.valueOf(row.get("Opening " + side)));
                BigDecimal period = new BigDecimal(String.valueOf(row.get(side)));
                BigDecimal closing = new BigDecimal(String.valueOf(row.get("Closing " + side)));
                assertEquals(0, opening.add(period)
                                       .compareTo(closing),
                        "opening + period should equal closing for " + side + " in " + row);
            }
        }
    }

    private void generateAndPublish() {
        String path = projectPath() + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT.getBytes(StandardCharsets.UTF_8));
        }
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

    private int createRecord(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private static String projectPath() {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        if (repository.hasCollection(projectPath())) {
            repository.removeCollection(projectPath());
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
