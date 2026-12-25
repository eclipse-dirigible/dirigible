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

import java.nio.file.Path;
import java.util.Map;

import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

import com.google.gson.JsonObject;

import io.restassured.http.ContentType;

/**
 * A project cloned with publish on is served right away, without a Publish in between (#9395). The
 * repository is one built and served by the test - no network.
 */
class GitClonePublishIT extends IntegrationTest {

    private static final String PROJECT = "git-clone-publish-it";

    @TempDir
    Path tempDir;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void aClonedProjectIsPublished() throws Exception {
        try (GitTestServer server = new GitTestServer(tempDir)) {
            server.createRepository(PROJECT, Map.of(PROJECT + "/project.json", "{\"guid\": \"" + PROJECT + "\"}", PROJECT + "/index.html",
                    "<p>git-clone-publish-it page</p>"));

            JsonObject clone = new JsonObject();
            clone.addProperty("repository", server.url(PROJECT));
            clone.addProperty("branch", "master");
            clone.addProperty("publish", true);

            restAssuredExecutor.execute(() -> {
                given().contentType(ContentType.JSON)
                       .body(clone.toString())
                       .when()
                       .post("/services/ide/git/workspace/clone")
                       .then()
                       .statusCode(200);

                given().when()
                       .get("/services/web/" + PROJECT + "/index.html")
                       .then()
                       .statusCode(200)
                       .body(containsString("git-clone-publish-it page"));
            });
        }
    }
}
