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
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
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
 * A decimal an intent declares with {@code scale: 0} is created with scale 0 by the generated
 * client-Java entity, and stays so across a later alter of its table that adds a column (#9329).
 * The generated {@code @Column} used to lose the 0 and the table was created as
 * {@code DECIMAL(5,2)}.
 */
class IntentDecimalScaleZeroIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "scalezero";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;

    private static final String INTENT_YAML = """
            name: scalezero
            description: a decimal declared with scale 0

            entities:
              - name: Asset
                fields:
                  - { name: id,            type: integer, primaryKey: true, generated: true }
                  - { name: disposalUnits, type: decimal, precision: 5, scale: 0 }
                  - { name: cost,          type: decimal, precision: 10, scale: 2 }
            """;

    private static final String INTENT_YAML_WITH_A_COLUMN = INTENT_YAML + """
                  - { name: note,          type: string, length: 50 }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Test
    void a_declared_scale_zero_is_created_and_survives_an_alter() throws Exception {
        generateProject(INTENT_YAML);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        assertThat(scaleOf("%DISPOSAL%UNITS")).as("scale 0 as declared")
                                              .isEqualTo(0);
        assertThat(scaleOf("%COST")).as("an explicit scale 2 is unchanged")
                                    .isEqualTo(2);

        generateProject(INTENT_YAML_WITH_A_COLUMN);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        assertThat(scaleOf("%DISPOSAL%UNITS")).as("still 0 after the alter that adds a column")
                                              .isEqualTo(0);
        assertThat(scaleOf("%NOTE")).as("the added column exists (the table was not refused)")
                                    .isEqualTo(0);
    }

    private int scaleOf(String columnPattern) throws Exception {
        List<Integer> scales = new ArrayList<>();
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet columns = connection.getMetaData()
                                              .getColumns(null, connection.getSchema(), "%", columnPattern)) {
            while (columns.next()) {
                if (columns.getString("TABLE_NAME")
                           .toUpperCase()
                           .contains("ASSET")) {
                    scales.add(columns.getInt("DECIMAL_DIGITS"));
                }
            }
        }
        assertThat(scales).as("the column [%s] of the generated Asset table", columnPattern)
                          .hasSize(1);
        return scales.get(0);
    }

    private void generateProject(String intent) {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(intent.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, intent.getBytes(StandardCharsets.UTF_8));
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
    }

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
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
    }
}
