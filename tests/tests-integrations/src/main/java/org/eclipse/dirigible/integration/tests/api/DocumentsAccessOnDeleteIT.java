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
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;

import java.nio.charset.StandardCharsets;

import org.eclipse.dirigible.components.base.http.roles.Roles;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.http.ContentType;

/**
 * Deleting a folder or a file deletes the access rules on it and under it: the rules are not left
 * behind to restrict whatever is created under that name next.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DocumentsAccessOnDeleteIT extends IntegrationTest {

    private static final String DOCUMENTS = "/services/documents";
    private static final String ACCESS = DOCUMENTS + "/access";
    /** The role the test user holds, so the rules restrict others but never the user deleting. */
    private static final String ROLE = Roles.RoleNames.ADMINISTRATOR;
    private static final String[] METHODS = {"READ", "WRITE"};
    private static final String ADMIN = "documents-delete-it-admin";
    private static final String PASSWORD = "documents-delete-it-password";

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SecurityUtil securityUtil;

    @BeforeEach
    void createAdministrator() {
        securityUtil.ensureUserInDefaultTenant(ADMIN, PASSWORD, Roles.RoleNames.ADMINISTRATOR);
    }

    @AfterEach
    void cleanUp() {
        restAssuredExecutor.execute(() -> {
            for (String path : new String[] {"/Acl", "/Acl/Inner", "/Acl/Inner/file.txt"}) {
                revoke(path);
            }
            given().contentType(ContentType.JSON)
                   .body("[\"/Acl\"]")
                   .when()
                   .delete(DOCUMENTS);
        }, ADMIN, PASSWORD);
    }

    @Test
    void deletingAFolderRemovesItsRulesAndTheOnesUnderItAndARecreatedFolderInheritsNothing() {
        restAssuredExecutor.execute(() -> {
            createFolder("/", "Acl");
            createFolder("/Acl", "Inner");
            upload("/Acl/Inner", "file.txt");
            grant("/Acl");
            grant("/Acl/Inner");
            grant("/Acl/Inner/file.txt");

            given().contentType(ContentType.JSON)
                   .body("[\"/Acl\"]")
                   .when()
                   .delete(DOCUMENTS)
                   .then()
                   .statusCode(204);

            for (String path : new String[] {"/Acl", "/Acl/Inner", "/Acl/Inner/file.txt"}) {
                assertNoRules(path);
            }

            createFolder("/", "Acl");
            createFolder("/Acl", "Inner");
            assertNoRules("/Acl");
            assertNoRules("/Acl/Inner");
        }, ADMIN, PASSWORD);
    }

    @Test
    void deletingAFileRemovesItsRules() {
        restAssuredExecutor.execute(() -> {
            createFolder("/", "Acl");
            upload("/Acl", "file.txt");
            grant("/Acl/file.txt");

            given().contentType(ContentType.JSON)
                   .body("[\"/Acl/file.txt\"]")
                   .when()
                   .delete(DOCUMENTS)
                   .then()
                   .statusCode(204);

            assertNoRules("/Acl/file.txt");
        }, ADMIN, PASSWORD);
    }

    private static void assertNoRules(String path) {
        given().when()
               .get(ACCESS + "?path=" + path)
               .then()
               .statusCode(200)
               .body("own", empty())
               .body("inherited", hasSize(0));
    }

    private static void createFolder(String parent, String name) {
        given().contentType(ContentType.JSON)
               .body("{\"parentFolder\":\"" + parent + "\",\"name\":\"" + name + "\"}")
               .when()
               .post(DOCUMENTS + "/folder")
               .then()
               .statusCode(200);
    }

    private static void upload(String folder, String fileName) {
        given().multiPart("file", fileName, "content".getBytes(StandardCharsets.UTF_8))
               .when()
               .post(DOCUMENTS + "?path=" + folder)
               .then()
               .statusCode(200);
    }

    private static void grant(String path) {
        for (String method : METHODS) {
            given().contentType(ContentType.JSON)
                   .body(body(path, method))
                   .when()
                   .put(ACCESS)
                   .then()
                   .statusCode(200);
        }
    }

    private static void revoke(String path) {
        for (String method : METHODS) {
            given().contentType(ContentType.JSON)
                   .body(body(path, method))
                   .when()
                   .delete(ACCESS);
        }
    }

    private static String body(String path, String method) {
        return "{\"path\":\"" + path + "\",\"method\":\"" + method + "\",\"role\":\"" + ROLE + "\"}";
    }
}
