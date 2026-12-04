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
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.sql.Connection;
import java.sql.Statement;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectUtil;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;

/**
 * A full-row update through a client-Java repository keeps the row's creation stamp: the store owns
 * the {@code @CreatedAt} / {@code @CreatedBy} columns on an update as it owns them on an insert, so
 * a PUT body that omits them does not clear them and one that sends other values does not replace
 * them.
 */
class JavaCreationStampIT extends IntegrationTest {

    private static final String PROJECT = "JavaCreationStampIT";
    private static final String ITEMS = "/services/java/" + PROJECT + "/stamp/ItemController";
    private static final long TIMEOUT_SECONDS = 30;

    @Autowired
    private IRepository repository;

    @Autowired
    private ProjectUtil projectUtil;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Test
    void an_update_keeps_the_stored_creation_stamp() {
        ClientJavaProjectDeployer.deploy(repository, projectUtil, synchronizationProcessor, PROJECT, PROJECT);

        // The insert ignores the stamp the body sends. The first call retries until the freshly
        // compiled route is registered.
        JsonPath[] created = new JsonPath[1];
        restAssuredExecutor.execute(() -> created[0] = given().contentType(ContentType.JSON)
                                                              .body("{\"Name\":\"original\",\"CreatedBy\":\"someone-else\","
                                                                      + "\"CreatedAt\":\"2000-01-01T00:00:00Z\"}")
                                                              .when()
                                                              .post(ITEMS)
                                                              .then()
                                                              .statusCode(200)
                                                              .body("CreatedBy", equalTo("admin"))
                                                              .body("CreatedAt", notNullValue())
                                                              .extract()
                                                              .jsonPath(),
                TIMEOUT_SECONDS);
        int id = created[0].getInt("Id");

        // The reference is the stamp as STORED, read back - and the create answered exactly that: the
        // store stamps at the precision the column keeps (microseconds), so the answer carries no
        // digits the row does not have (a Linux clock gives nanoseconds).
        String[] stored = new String[1];
        restAssuredExecutor.execute(() -> stored[0] = given().when()
                                                             .get(ITEMS + "/" + id)
                                                             .then()
                                                             .statusCode(200)
                                                             .body("CreatedBy", equalTo("admin"))
                                                             .extract()
                                                             .jsonPath()
                                                             .getString("CreatedAt"),
                TIMEOUT_SECONDS);
        String createdAt = stored[0];
        assertNotNull(createdAt);
        assertEquals(createdAt, created[0].getString("CreatedAt"), "the create answers the stamp as stored");

        // A body that sends another stamp: the stored one is answered and kept.
        put(id, "{\"Name\":\"sent\",\"CreatedBy\":\"someone-else\",\"CreatedAt\":\"2000-01-01T00:00:00Z\","
                + "\"UpdatedBy\":\"someone-else\"}", "sent", createdAt);
        get(id, "sent", createdAt);

        // A body without the stamp: the stored one is answered and kept, not cleared.
        put(id, "{\"Name\":\"omitted\"}", "omitted", createdAt);
        get(id, "omitted", createdAt);
    }

    private void put(int id, String body, String name, String createdAt) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .put(ITEMS + "/" + id)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Name", equalTo(name))
                                                 .body("CreatedBy", equalTo("admin"))
                                                 .body("CreatedAt", equalTo(createdAt))
                                                 .body("UpdatedBy", equalTo("admin")),
                TIMEOUT_SECONDS);
    }

    private void get(int id, String name, String createdAt) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ITEMS + "/" + id)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Name", equalTo(name))
                                                 .body("CreatedBy", equalTo("admin"))
                                                 .body("CreatedAt", equalTo(createdAt)),
                TIMEOUT_SECONDS);
    }

    @AfterEach
    void dropTable() throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS \"STAMP_ITEM\"");
        }
    }
}
