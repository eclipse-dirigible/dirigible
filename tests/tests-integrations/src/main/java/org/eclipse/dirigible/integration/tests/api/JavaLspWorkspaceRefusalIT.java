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
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.callable.CallableResultAndNoException;
import org.eclipse.dirigible.components.ide.lsp.java.process.JdtLsManager;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

import io.restassured.response.Response;

/**
 * A Java language server is only looked up or started over one of the caller's own existing
 * workspaces. A workspace name that is not a single folder name is answered {@code 400}, one the
 * caller does not have {@code 404}, and either way nothing is created on disk and no server is
 * started - over the query endpoints and over the editor's websocket, which closes the session with
 * a reason the editor shows. The refusal comes before the server's own availability, so the class
 * needs no JDT.LS distribution.
 */
class JavaLspWorkspaceRefusalIT extends IntegrationTest {

    private static final String DEVELOPER = "lsp-developer";
    private static final String PASSWORD = "lsp-developer-password";
    private static final String CALL_HIERARCHY = "/services/ide/java-lsp/call-hierarchy/prepare";
    private static final String TYPE_HIERARCHY = "/services/ide/java-lsp/type-hierarchy/subtypes";

    /** WebSocket close status: the session breaks the server's policy. */
    private static final int POLICY_VIOLATION = 1008;

    @LocalServerPort
    private int port;

    @Autowired
    private JdtLsManager manager;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @BeforeEach
    void developer() {
        securityUtil.ensureRole("DEVELOPER");
        securityUtil.ensureUserInDefaultTenant(DEVELOPER, PASSWORD, "DEVELOPER");
    }

    @Test
    void refusesAWorkspaceNameThatLeavesTheCallersFolder() {
        String escape = "../../../../../../" + unique();

        Response response = asDeveloper(() -> post(CALL_HIERARCHY, "\"" + escape + "\""));

        assertEquals(400, response.statusCode(), response.asString());
        response.then()
                .body("message", containsString("Workspace name [" + escape + "] must be a single folder name"));
        assertFalse(Files.exists(workspaceFolder(DEVELOPER, escape)), "a folder was created for " + escape);
        assertFalse(manager.isRunning(DEVELOPER, escape));
    }

    @Test
    void refusesAWorkspaceTheCallerDoesNotHave() {
        String missing = unique();

        Response named = asDeveloper(() -> post(TYPE_HIERARCHY, "\"" + missing + "\""));
        Response numbered = asDeveloper(() -> post(CALL_HIERARCHY, "5"));

        assertEquals(404, named.statusCode(), named.asString());
        named.then()
             .body("message", containsString("Workspace [" + missing + "] does not exist"));
        assertEquals(404, numbered.statusCode(), numbered.asString());
        assertFalse(Files.exists(workspaceFolder(DEVELOPER, missing)), "a folder was created for " + missing);
        assertFalse(manager.isRunning(DEVELOPER, missing));
    }

    @Test
    void closesAnEditorSessionForAWorkspaceNameThatLeavesTheCallersFolder() throws Exception {
        String escape = "../../" + unique();

        Closed closed = openEditorSession(escape);

        assertEquals(POLICY_VIOLATION, closed.status());
        assertTrue(closed.reason()
                         .contains("must be a single folder name"),
                closed.reason());
        assertFalse(Files.exists(workspaceFolder("admin", escape)), "a folder was created for " + escape);
    }

    @Test
    void closesAnEditorSessionForAWorkspaceTheCallerDoesNotHave() throws Exception {
        String missing = unique();

        Closed closed = openEditorSession(missing);

        assertEquals(POLICY_VIOLATION, closed.status());
        assertEquals("Workspace [" + missing + "] does not exist", closed.reason());
        assertFalse(manager.isRunning("admin", missing));
    }

    @Test
    void repeatsARefusedWorkspaceNameWithoutItsControlCharacters() throws Exception {
        String missing = unique();

        Response response = asDeveloper(() -> post(TYPE_HIERARCHY, "\"" + missing + "\\r\\nINFO forged\""));
        Closed closed = openEditorSession(missing + "\nINFO forged");

        assertEquals(404, response.statusCode(), response.asString());
        response.then()
                .body("message", equalTo("Workspace [" + missing + "__INFO forged] does not exist"));
        assertEquals("Workspace [" + missing + "_INFO forged] does not exist", closed.reason());
    }

    private static String unique() {
        return "lsp-refused-" + UUID.randomUUID();
    }

    private static Response post(String path, String workspaceJson) {
        return given().contentType("application/json")
                      .body("{\"workspace\":" + workspaceJson + ",\"uri\":\"file:///workspace/x/A.java\",\"line\":0,\"character\":0}")
                      .post(path);
    }

    private Response asDeveloper(CallableResultAndNoException<Response> request) {
        return restAssuredExecutor.executeWithResult(request, "localhost", DEVELOPER, PASSWORD);
    }

    /** Where the workspace would lie on disk if the name were taken as it came. */
    private static Path workspaceFolder(String user, String workspace) {
        return Paths.get(DirigibleConfig.REPOSITORY_LOCAL_ROOT_FOLDER.getStringValue(), "dirigible", "repository", "root", "users", user,
                workspace)
                    .toAbsolutePath()
                    .normalize();
    }

    /** Opens the editor's websocket as {@code admin} and waits for the server to close it. */
    private Closed openEditorSession(String workspace) throws Exception {
        String credentials = Base64.getEncoder()
                                   .encodeToString("admin:admin".getBytes(StandardCharsets.UTF_8));
        URI uri = URI.create(
                "ws://localhost:" + port + "/websockets/ide/java-lsp?workspace=" + URLEncoder.encode(workspace, StandardCharsets.UTF_8));
        CompletableFuture<Closed> closed = new CompletableFuture<>();
        HttpClient.newHttpClient()
                  .newWebSocketBuilder()
                  .header("Authorization", "Basic " + credentials)
                  .buildAsync(uri, new WebSocket.Listener() {
                      @Override
                      public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                          closed.complete(new Closed(statusCode, reason));
                          return null;
                      }

                      @Override
                      public void onError(WebSocket webSocket, Throwable error) {
                          closed.completeExceptionally(error);
                      }
                  })
                  .get(10, SECONDS);
        return closed.get(30, SECONDS);
    }

    private record Closed(int status, String reason) {
    }
}
