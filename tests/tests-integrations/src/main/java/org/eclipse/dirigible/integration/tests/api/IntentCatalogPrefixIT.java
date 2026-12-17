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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * An intent whose name the catalog's namespace does not spell as it is (dirigible #9497):
 * {@code sales_orders} is written as {@code salesorders-model}, the template engine's rule for the
 * model file {@code sales_orders.model}. Every key the intent engine builds into that catalog - an
 * action's label, a create-from's dialog texts, a user task's name, the glue's refusals - must name
 * the same namespace, or a language catalog translating it is never read.
 */
class IntentCatalogPrefixIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "catalog-prefix-it";
    private static final String CATALOG = "i18n/en-US/sales_orders.model.json";
    private static final String NAMESPACE = "salesorders-model";

    /** A key into one of the project's catalogs, as a generated file names it. */
    private static final Pattern CATALOG_REFERENCE = Pattern.compile(Pattern.quote(PROJECT) + ":([A-Za-z0-9_.:-]+?-model)\\b");

    private static final String INTENT = """
            name: sales_orders
            languages: [en, bg]
            entities:
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true }
              - name: Ticket
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, required: true }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer, required: true }
              - name: Callback
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: outcome, type: string }
                  - { name: ticket,  type: integer }
            generates:
              - name: record-callback
                from: Ticket
                to: Callback
                label: Record Callback
                description: "Records that {Customer} was called back about ticket {number}."
                map: { ticket: id }
            processes:
              - name: TicketReview
                trigger: { onCreate: Ticket }
                steps:
                  - { name: review, kind: userTask, args: { assignee: reviewer } }
                  - { name: done, kind: end }
            permissions:
              - { role: Reviewer, description: Reviewer, can: [Ticket:read] }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void every_key_the_intent_builds_names_the_catalog_the_model_is_written_under() {
        write("app.intent", INTENT);

        generate();

        JsonObject catalog = JsonParser.parseString(content(CATALOG))
                                       .getAsJsonObject();
        assertEquals(Set.of(NAMESPACE), catalog.keySet(), "the template engine writes the catalog under its own rule");

        Map<String, Set<String>> namespaces = new TreeMap<>();
        collectReferences(repository.getCollection(projectPath()), namespaces);
        assertEquals(Set.of(NAMESPACE), namespaces.keySet(), "every generated key names the written catalog: " + namespaces);

        JsonObject texts = catalog.getAsJsonObject(NAMESPACE);
        assertResolves(texts, "actions.record-callback", "Record Callback");
        assertResolves(texts, "actionTexts.record-callback.description", "Records that {Customer} was called back about ticket {number}.");
        assertResolves(texts, "processes.review", null);
    }

    /** Collects, per namespace, the generated files that name it, skipping the catalogs themselves. */
    private static void collectReferences(ICollection collection, Map<String, Set<String>> namespaces) {
        for (IResource resource : collection.getResources()) {
            if (resource.isBinary() || resource.getPath()
                                               .contains("/i18n/")) {
                continue;
            }
            Matcher matcher = CATALOG_REFERENCE.matcher(new String(resource.getContent(), StandardCharsets.UTF_8));
            while (matcher.find()) {
                namespaces.computeIfAbsent(matcher.group(1), any -> new TreeSet<>())
                          .add(resource.getName());
            }
        }
        for (ICollection child : collection.getCollections()) {
            collectReferences(child, namespaces);
        }
    }

    private static void assertResolves(JsonObject texts, String path, String expected) {
        JsonElement node = texts;
        for (String segment : path.split("\\.")) {
            assertTrue(node.isJsonObject() && node.getAsJsonObject()
                                                  .has(segment),
                    "the catalog has no [" + path + "]: " + texts);
            node = node.getAsJsonObject()
                       .get(segment);
        }
        if (expected != null) {
            assertEquals(expected, node.getAsString(), path);
        }
    }

    private void generate() {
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

    private void write(String fileName, String content) {
        repository.createResource(projectPath() + "/" + fileName, content.getBytes(StandardCharsets.UTF_8));
    }

    private String content(String fileName) {
        return new String(repository.getResource(projectPath() + "/" + fileName)
                                    .getContent(),
                StandardCharsets.UTF_8);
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
