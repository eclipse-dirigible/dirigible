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
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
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
 * Two language seeds of one entity are two sets of translations (#9595). Each language's seed is
 * its own CSV and .csvim into the one {@code
 *
<TABLE>
 * _LANG}; matched by a {@code GUID} every seed numbered from 1, the seed imported last took over
 * the other language's rows, and any later publish that re-imported one language erased the other.
 * They are matched by {@code Id} and {@code Language} now.
 */
class LanguageSeedsTwoLanguagesIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "language-seeds-two-languages";
    private static final String LANGUAGE_TABLE = "AUDITLANG_CURRENCY_LANG";

    private static final String INTENT = """
            name: auditlang
            languages: [en, bg, de]
            entities:
              - name: Currency
                kind: setting
                multilingual: true
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
            seeds:
              - name: currencies
                entity: Currency
                rows:
                  - { id: 1, name: Euro }
                  - { id: 2, name: US Dollar }
                  - { id: 3, name: British Pound }
            %s
              - name: currencies-bg
                entity: Currency
                language: bg
                rows:
                  - { id: 1, name: Евро }
                  - { id: 2, name: Щатски долар }
                  - { id: 3, name: Британска лира }
            %s
              - name: currencies-de
                entity: Currency
                language: de
                rows:
                  - { id: 1, name: Euro }
                  - { id: 2, name: US-Dollar }
                  - { id: 3, name: Britisches Pfund }
            """;

    private static final List<String> THREE_IN_EACH_LANGUAGE =
            List.of("1|bg|Евро", "1|de|Euro", "2|bg|Щатски долар", "2|de|US-Dollar", "3|bg|Британска лира", "3|de|Britisches Pfund");

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Test
    void both_languages_keep_their_translations_after_each_publish() {
        publish(INTENT.formatted("", ""));
        awaitTranslations(THREE_IN_EACH_LANGUAGE);

        // One more currency, translated into one language only: that language is re-imported, the
        // other stays as it is.
        publish(INTENT.formatted("      - { id: 4, name: Swiss Franc }", "      - { id: 4, name: Швейцарски франк }"));
        List<String> withTheFourth = new ArrayList<>(THREE_IN_EACH_LANGUAGE);
        withTheFourth.add("4|bg|Швейцарски франк");
        awaitTranslations(withTheFourth);
    }

    private void awaitTranslations(List<String> expected) {
        await().atMost(Duration.ofMinutes(2))
               .pollInterval(Duration.ofSeconds(1))
               .untilAsserted(() -> assertEquals(expected, translations()));
    }

    private List<String> translations() throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(
                        "SELECT \"Id\", \"Language\", \"Name\" FROM \"" + LANGUAGE_TABLE + "\" ORDER BY \"Id\", \"Language\"")) {
            while (result.next()) {
                rows.add(result.getInt(1) + "|" + result.getString(2) + "|" + result.getString(3));
            }
        }
        return rows;
    }

    private void publish(String intent) {
        writeResource(projectPath() + "/app.intent", intent);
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

    private void writeResource(String path, String content) {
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
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
