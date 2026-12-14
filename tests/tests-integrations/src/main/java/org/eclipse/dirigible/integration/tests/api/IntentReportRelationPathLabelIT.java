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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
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
 * dirigible #9321: a report dimension that ends in a to-one relation reached through another
 * relation (<code>JournalEntry.Company</code>, the last one in another model) shows that target's
 * name, not its raw key, and still groups by the key - two companies with the same name stay two
 * rows.
 */
class IntentReportRelationPathLabelIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String OWNER = "relpath-companies";
    private static final String CONSUMER = "relpath-journal";

    private static final String OWNER_INTENT = """
            name: relpathcompanies
            description: relation path label fixture - the owner of the last relation

            entities:
              - name: Company
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }

            seeds:
              - name: companies
                entity: Company
                rows:
                  - { id: 1, name: Acme }
                  - { id: 2, name: Acme }
            """;

    private static final String CONSUMER_INTENT = """
            name: relpathjournal
            description: relation path label fixture - a report grouped by a relation of a relation

            uses:
              - { model: relpathcompanies, project: relpath-companies }

            entities:
              - name: JournalEntry
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Company, kind: manyToOne, to: Company, model: relpathcompanies, required: true }
              - name: JournalEntryItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: JournalEntry, kind: manyToOne, to: JournalEntry, required: true }

            reports:
              - name: ItemsByCompany
                source: JournalEntryItem
                dimensions: [JournalEntry.Company]
                measures: ["sum(amount)"]
            """;

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    private final String entries = "/services/java/" + CONSUMER + "/gen/relpathjournal/api/journalentry/JournalEntryController";
    private final String items = "/services/java/" + CONSUMER + "/gen/relpathjournal/api/journalentryitem/JournalEntryItemController";
    private final String report = "/services/java/" + CONSUMER + "/gen/itemsbycompany/api/reports/ItemsByCompanyController";

    @Test
    void the_report_shows_the_companys_name_and_keeps_two_same_named_companies_apart() {
        writeIntent(OWNER, OWNER_INTENT);
        generateProject(OWNER);
        writeIntent(CONSUMER, CONSUMER_INTENT);
        generateProject(CONSUMER);

        String query = contentOf(CONSUMER, "ItemsByCompany.report");
        assertTrue(query.contains("_COMPANY_NAME") || query.contains("\"COMPANY_NAME\""), "the label is selected: " + query);

        publishProject(OWNER);
        publishProject(CONSUMER);
        synchronizationProcessor.forceProcessSynchronizers();

        for (int company = 1; company <= 2; company++) {
            int entry = createEntry(company);
            post(items, "{\"Amount\":" + (company * 10) + ",\"JournalEntry\":" + entry + "}");
        }

        restAssuredExecutor.execute(() -> {
            List<Map<String, Object>> rows = given().when()
                                                    .get(report)
                                                    .then()
                                                    .statusCode(200)
                                                    .body("size()", equalTo(2))
                                                    .extract()
                                                    .jsonPath()
                                                    .getList("$");
            for (Map<String, Object> row : rows) {
                assertTrue(row.containsValue("Acme"), "the company's name, not its key: " + row);
            }
        }, 60);
    }

    private int createEntry(int company) {
        AtomicReference<Integer> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body("{\"Company\":" + company + "}")
                                                        .when()
                                                        .post(entries)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .jsonPath()
                                                        .getInt("Id")),
                60);
        return id.get();
    }

    private void post(String url, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .post(url)
                                                 .then()
                                                 .statusCode(200),
                60);
    }

    private void generateProject(String project) {
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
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

    private void publishProject(String project) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeIntent(String project, String yaml) {
        String path = projectPath(project) + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(yaml.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, yaml.getBytes(StandardCharsets.UTF_8));
        }
    }

    private String contentOf(String project, String fileName) {
        return new String(repository.getResource(projectPath(project) + "/" + fileName)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(CONSUMER, OWNER)) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
            if (repository.hasCollection(projectPath(project))) {
                repository.removeCollection(projectPath(project));
            }
        }
    }
}
