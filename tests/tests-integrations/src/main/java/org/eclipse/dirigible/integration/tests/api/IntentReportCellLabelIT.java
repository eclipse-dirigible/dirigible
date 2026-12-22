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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;

/**
 * #9588: a create-from that reads a balance report refuses a cell its target cannot hold naming the
 * column by the label the report heads it with, in the reader's language - not by the alias the row
 * is keyed by.
 */
class IntentReportCellLabelIT extends IntegrationTest {

    private static final long TIMEOUT_SECONDS = 90;
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "reportcells";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String EVENTS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT;
    private static final String ACCOUNTS = API + "/account/AccountController";
    private static final String JOURNALS = API + "/journal/JournalController";
    private static final String JOURNAL_LINES = API + "/journal/JournalLineController";
    private static final String TENTHS_BALANCES = EVENTS + "/TenthsBalancesGenerate/run";

    private static final String INTENT_YAML = """
            name: reportcells
            entities:
              - name: EntryStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }
              - name: FiscalYear
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: name,      type: string, length: 20 }
                  - { name: startDate, type: date, required: true }
                  - { name: endDate,   type: date, required: true }
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true, length: 20 }
              - name: Journal
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date, required: true }
                relations:
                  - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
              - name: JournalLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Journal, kind: manyToOne, to: Journal, composition: true, required: true }
                  - { name: Account, kind: manyToOne, to: Account, required: true }
              # A balance in tenths: an amount with cents cannot be written into it without rounding.
              - name: TenthsBalance
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: debit, type: decimal, precision: 18, scale: 1 }
                relations:
                  - { name: Year,    kind: manyToOne, to: FiscalYear }
                  - { name: Account, kind: manyToOne, to: Account, required: true }

            seeds:
              - name: entry-statuses
                entity: EntryStatus
                rows:
                  - { id: 1, name: DRAFT,     stage: draft }
                  - { id: 2, name: POSTED,    stage: live }
                  - { id: 3, name: CANCELLED, stage: cancelled }

            transitions:
              - name: PostJournal
                forEntity: Journal
                from: [DRAFT]
                setStatus: POSTED

            reports:
              - name: YearBalance
                kind: balance
                source: JournalLine
                date: Journal.date
                debit: debit
                credit: credit
                dimensions: [Account.id]

            generates:
              - name: tenthsBalances
                from: FiscalYear
                to: TenthsBalance
                label: Balances in tenths
                fromReport: YearBalance
                parameters: { fromDate: startDate, toDate: endDate }
                backReference: Year
                map: { Account: Account.id, debit: closingDebit }
            """;

    /** The report's Bulgarian catalog, as a translator writes it: the column a refused cell names. */
    private static final String YEAR_BALANCE_BG = """
            { "YearBalance-report": { "t": { "ClosingDebit": "Крайно салдо дебит" } } }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_cell_the_target_cannot_hold_is_refused_naming_the_column_by_its_label() {
        generateProject();
        writeProjectFile("i18n/bg-BG/YearBalance.report.json", YEAR_BALANCE_BG);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int expense = create(ACCOUNTS, "{\"Code\":\"600\"}");
        int cash = create(ACCOUNTS, "{\"Code\":\"501\"}");
        int year = create(API + "/fiscalyear/FiscalYearController",
                "{\"Name\":\"2020\",\"StartDate\":\"2020-01-01\",\"EndDate\":\"2020-12-31\"}");
        int journal = create(JOURNALS, "{\"Date\":\"2020-03-01\"}");
        create(JOURNAL_LINES, "{\"Journal\":" + journal + ",\"Account\":" + expense + ",\"Debit\":150.25}");
        create(JOURNAL_LINES, "{\"Journal\":" + journal + ",\"Account\":" + cash + ",\"Credit\":150.25}");
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + journal + "}")
                                                 .when()
                                                 .post(EVENTS + "/PostJournalTransition/run")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);

        JsonPath english = refused(year, null);
        assertTrue(english.getString("message")
                          .contains(
                                  "report column [Closing Debit] holds [150.25], which a field of 1 decimal places cannot hold without rounding"),
                english.prettify());
        assertTrue(english.getString("messageKey")
                          .endsWith(".checks.generateReportValueRounding"),
                english.prettify());
        assertEquals("Closing Debit", english.getString("messageParams.column"));

        JsonPath bulgarian = refused(year, "bg");
        assertTrue(bulgarian.getString("message")
                            .contains(
                                    "колоната [Крайно салдо дебит] на справката съдържа [150.25], което поле с 1 знака след десетичната запетая не може да съхрани без закръгляне"),
                bulgarian.prettify());
        assertEquals("Крайно салдо дебит", bulgarian.getString("messageParams.column"));
    }

    /** The run refused with 400, its JSON read from the text the create-from answers it as. */
    private JsonPath refused(int year, String language) {
        AtomicReference<String> body = new AtomicReference<>();
        restAssuredExecutor.execute(() -> body.set(request(language).contentType("application/json")
                                                                    .body("{\"id\":" + year + "}")
                                                                    .when()
                                                                    .post(TENTHS_BALANCES)
                                                                    .then()
                                                                    .statusCode(400)
                                                                    .extract()
                                                                    .asString()),
                TIMEOUT_SECONDS);
        return JsonPath.from(body.get());
    }

    /** A request in the language given, or with no Accept-Language at all. */
    private static RequestSpecification request(String language) {
        return language == null ? given() : given().header("Accept-Language", language);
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
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeProjectFile("app.intent", INTENT_YAML);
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
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private void writeProjectFile(String relativePath, String content) {
        String path = PROJECT_PATH + "/" + relativePath;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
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
