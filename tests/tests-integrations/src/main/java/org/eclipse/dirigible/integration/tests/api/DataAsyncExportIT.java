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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.http.ContentType;

/**
 * The asynchronous export the IDE's SQL view starts and its header lists (#9099), driven through
 * the endpoints they call: an export whose statement the database refuses is listed FAILED with the
 * database's own words - it used to be listed FINISHED, with an empty file - and an answered one is
 * listed FINISHED.
 */
// One Dirigible boot for the whole class: each method names its own export.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DataAsyncExportIT extends IntegrationTest {

    private static final String EXPORTS = "/services/data/export-async/";

    private static final long TIMEOUT_SECONDS = 60;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void an_export_whose_statement_the_database_refuses_is_listed_failed_with_the_databases_reason() {
        // Quoted, so the name keeps its case on every dialect and the database's message quotes it.
        start("asyncitrefused", "SELECT * FROM \"async_export_it_no_such_table\"");

        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EXPORTS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(export("asyncitrefused", "status"), equalTo("FAILED"))
                                                 .body(export("asyncitrefused", "message"), containsString("async_export_it_no_such_table"))
                                                 .body(export("asyncitrefused", "message"), not(startsWith("The statement failed"))),
                TIMEOUT_SECONDS);
    }

    @Test
    void an_export_whose_statement_the_database_answers_is_listed_finished() {
        start("asyncitfinished", "SELECT 1 AS ONE");

        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EXPORTS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(export("asyncitfinished", "status"), equalTo("FINISHED"))
                                                 .body(export("asyncitfinished", "message"), nullValue()),
                TIMEOUT_SECONDS);
    }

    private void start(String name, String statement) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.TEXT)
                                                 .queryParam("name", name)
                                                 .body(statement)
                                                 .when()
                                                 .post(EXPORTS + "DefaultDB")
                                                 .then()
                                                 .statusCode(200));
    }

    /** A field of the listed export whose name carries the given one. */
    private static String export(String name, String field) {
        return "find { it.name.contains('" + name + "') }." + field;
    }
}
