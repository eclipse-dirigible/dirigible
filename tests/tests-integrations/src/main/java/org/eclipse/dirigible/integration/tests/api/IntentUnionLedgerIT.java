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
import static org.hamcrest.Matchers.equalTo;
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

/**
 * dirigible #9336: an account card ({@code kind: ledger}) over a {@code union:} of the posted lines
 * and an opening-balance register keyed by fiscal year, end to end - generated, compiled, published
 * and called over HTTP against the database the suite runs on. A window starting on 1 January opens
 * with the year's register rows and everything posted before it, a mid-year window with those and
 * the lines posted since, and the running balance is continuous across the two members.
 */
class IntentUnionLedgerIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "union-ledger";
    private static final String MODEL = "books";
    private static final String CARD = "/services/java/" + PROJECT + "/gen/accountcard/api/reports/AccountCardController";

    private static final String INTENT = """
            name: books
            description: account card over the posted lines and an opening register

            entities:
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true, length: 20 }
              - name: JournalEntry
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date, required: true }
              - name: JournalEntryItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                  - { name: Account,      kind: manyToOne, to: Account, required: true }
              - name: OpeningBalance
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: year,   type: integer, required: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, required: true }

            reports:
              - name: AccountCard
                kind: ledger
                union:
                  - { source: JournalEntryItem, date: JournalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: Account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: Account } }
                account: account
                columns: [source]
            """;

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void the_card_opens_with_the_register_and_runs_its_balance_across_both_members() {
        writeResource("app.intent", INTENT);
        generateProject();
        // The card's Bulgarian catalog, as a translator writes it, keyed as the generated en-US one.
        writeResource("i18n/bg-BG/AccountCard.report.json",
                "{ \"AccountCard-report\": { \"t\": { \"paramFromDate\": \"От дата\", \"paramAccount\": \"Сметка\" } } }");
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        String api = "/services/java/" + PROJECT + "/gen/" + MODEL + "/api";
        int receivables = create(api + "/account/AccountController", "{\"Code\":\"4110\"}");
        int other = create(api + "/account/AccountController", "{\"Code\":\"5010\"}");
        String entries = api + "/journalentry/JournalEntryController";
        int previousYear = create(entries, "{\"EntryDate\":\"2025-12-31\"}");
        int newYearsDay = create(entries, "{\"EntryDate\":\"2026-01-01\"}");
        int march = create(entries, "{\"EntryDate\":\"2026-03-15\"}");
        String items = api + "/journalentry/JournalEntryItemController";
        create(items, item(previousYear, receivables, "\"Debit\":30"));
        create(items, item(newYearsDay, receivables, "\"Debit\":70"));
        create(items, item(march, receivables, "\"Debit\":500"));
        create(items, item(march, other, "\"Credit\":200"));
        create(items, item(march, receivables, "\"Credit\":25"));
        String register = api + "/openingbalance/OpeningBalanceController";
        create(register, "{\"Year\":2026,\"Account\":" + receivables + ",\"Debit\":1000}");
        create(register, "{\"Year\":2026,\"Account\":" + other + ",\"Credit\":400}");
        create(register, "{\"Year\":2027,\"Account\":" + receivables + ",\"Debit\":9999}");

        // A window starting on 1 January opens with the register row dated then and the year before.
        List<Map<String, Object>> january = card("2026-01-01", "2026-12-31", receivables);
        assertBalances(List.of("1030", "1100", "1600", "1575", "1575"), january);
        assertEquals(List.of("Opening balance", "Closing balance"), List.of(january.get(0)
                                                                                   .get("Line"),
                january.get(4)
                       .get("Line")));
        assertAmount("570", january.get(4), "Debit");
        assertAmount("25", january.get(4), "Credit");

        // A mid-year window adds the line posted on 1 January to the opening.
        assertBalances(List.of("1100", "1600", "1575", "1575"), card("2026-02-01", "2026-12-31", receivables));

        // A window reaching back before the register's date lists its row, ahead of that day's posted line.
        List<Map<String, Object>> wide = card("2025-06-01", "2026-12-31", receivables);
        assertBalances(List.of("0", "30", "1030", "1100", "1600", "1575", "1575"), wide);
        assertEquals(List.of("JournalEntryItem", "OpeningBalance", "JournalEntryItem"), List.of(wide.get(1)
                                                                                                    .get("Source"),
                wide.get(2)
                    .get("Source"),
                wide.get(3)
                    .get("Source")));

        // Another account carries its own register row as its opening.
        assertBalances(List.of("-400", "-600", "-600"), card("2026-01-01", "2026-12-31", other));

        // An unreadable parameter is named in the reader's language, as the page labels its input (#9617).
        assertRefusedInBulgarian("fromDate", "„abc“ не е валидна стойност за „От дата“");
        assertRefusedInBulgarian("account", "„abc“ не е валидна стойност за „Сметка“");
    }

    private void assertRefusedInBulgarian(String parameter, String message) {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg-BG")
                                                 .queryParam(parameter, "abc")
                                                 .when()
                                                 .get(CARD)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo(message)),
                60);
    }

    private static String item(int entry, int account, String side) {
        return "{\"JournalEntry\":" + entry + ",\"Account\":" + account + "," + side + "}";
    }

    /** The account card of the window, in the order the report returns it. */
    private List<Map<String, Object>> card(String from, String to, int account) {
        AtomicReference<List<Map<String, Object>>> rows = new AtomicReference<>();
        restAssuredExecutor.execute(() -> rows.set(given().queryParam("fromDate", from)
                                                          .queryParam("toDate", to)
                                                          .queryParam("account", account)
                                                          .when()
                                                          .get(CARD)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("$")),
                60);
        return rows.get();
    }

    private static void assertBalances(List<String> expected, List<Map<String, Object>> rows) {
        assertEquals(expected.size(), rows.size(), "rows " + rows);
        for (int i = 0; i < expected.size(); i++) {
            assertAmount(expected.get(i), rows.get(i), "Balance");
        }
    }

    private static void assertAmount(String expected, Map<String, Object> row, String column) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(String.valueOf(row.get(column)))), column + " in " + row);
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                60);
        return id.get();
    }

    /**
     * Generate the model files from the intent and drive model-to-code from the response's own plan.
     */
    private void generateProject() {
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
    }

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeResource(String file, String content) {
        String path = projectPath() + "/" + file;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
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
    }
}
