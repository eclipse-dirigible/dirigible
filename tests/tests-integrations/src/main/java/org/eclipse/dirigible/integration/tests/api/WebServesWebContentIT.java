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

import java.util.List;

import org.eclipse.dirigible.components.base.http.roles.Roles;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectDeployer;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The web endpoint serves a published project's web content and never its server-side files.
 * <p>
 * A project carries its pages and scripts beside the files the server runs or generates from: its
 * client Java, its intent, its job descriptors, their script handlers. Every signed-in user can
 * load the pages, so the endpoint must tell the two apart by itself - a project that declares no
 * {@code exposes} list (an intent-generated one does not) must not hand its sources to its end
 * users. The administrator's ways of reading them, the IDE editors and the repository API, are
 * unaffected.
 */
// One boot for the class: the tests only read the one project published in setUp.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class WebServesWebContentIT extends IntegrationTest {

    private static final String PROJECT = "web-content-it";
    private static final String WEB = "/services/web/" + PROJECT;

    private static final String ADMIN = "web-content-it-admin";
    private static final String PLAIN = "web-content-it-user";
    private static final String PASSWORD = "web-content-it-password";

    /** Server-side files of the fixture, as project-relative paths. */
    private static final List<String> SERVER_SIDE_FILES =
            List.of("custom/HelloController.java", "app.intent", "jobs/nightly.job", "jobs/nightly-handler.ts");

    @Autowired
    private ProjectDeployer projectDeployer;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SecurityUtil securityUtil;

    private static boolean deployed;

    @BeforeEach
    void setUp() {
        securityUtil.ensureUserInDefaultTenant(ADMIN, PASSWORD, Roles.RoleNames.ADMINISTRATOR);
        securityUtil.ensureUserInDefaultTenant(PLAIN, PASSWORD);
        if (!deployed) {
            projectDeployer.deploy("WebServesWebContentIT/" + PROJECT);
            deployed = true;
        }
    }

    @Test
    void a_user_without_a_role_gets_the_page_and_its_script() {
        restAssuredExecutor.execute(() -> {
            given().when()
                   .get(WEB + "/index.html")
                   .then()
                   .statusCode(200)
                   .body(containsString("web-content-it page"));

            given().when()
                   .get(WEB + "/")
                   .then()
                   .statusCode(200)
                   .body(containsString("web-content-it page"));

            given().when()
                   .get(WEB + "/js/app.js")
                   .then()
                   .statusCode(200)
                   .body(containsString("web-content-it script"));
        }, PLAIN, PASSWORD);
    }

    @Test
    void a_user_without_a_role_is_refused_the_server_side_files() {
        restAssuredExecutor.execute(() -> {
            for (String file : SERVER_SIDE_FILES) {
                assertRefused(WEB + "/" + file);
            }
            // spellings a case-insensitive or Windows file system resolves to the same file
            assertRefused(WEB + "/custom/HelloController.JAVA");
            assertRefused(WEB + "/custom/HelloController.java.");
        }, PLAIN, PASSWORD);
    }

    @Test
    void the_administrator_is_refused_them_too_and_reads_them_where_the_ide_does() {
        restAssuredExecutor.execute(() -> {
            for (String file : SERVER_SIDE_FILES) {
                assertRefused(WEB + "/" + file);
                given().when()
                       .get("/services/core/repository/registry/public/" + PROJECT + "/" + file)
                       .then()
                       .statusCode(200);
            }
        }, ADMIN, PASSWORD);
    }

    @Test
    void the_ide_pages_the_preview_and_the_published_controller_keep_working() {
        restAssuredExecutor.execute(() -> {
            // IDE editors and views are platform web content served by the same endpoint
            given().when()
                   .get("/services/web/editor-intent/editor.html")
                   .then()
                   .statusCode(200);
            given().when()
                   .get("/services/web/view-preview/preview.html")
                   .then()
                   .statusCode(200);
            // the preview opens a project's OpenAPI document in Swagger UI through the web endpoint
            given().when()
                   .get("/services/web/view-swagger/ui/index.html")
                   .then()
                   .statusCode(200);
            given().when()
                   .get(WEB + "/api/hello.openapi")
                   .then()
                   .statusCode(200)
                   .body(containsString("\"openapi\""));
            // the refused source is still what runs
            given().when()
                   .get("/services/java/" + PROJECT + "/custom/HelloController/greeting")
                   .then()
                   .statusCode(200)
                   .body(containsString("hello"));
        }, ADMIN, PASSWORD);
    }

    private static void assertRefused(String path) {
        given().when()
               .get(path)
               .then()
               .statusCode(403)
               .body(containsString("not web content"));
    }
}
