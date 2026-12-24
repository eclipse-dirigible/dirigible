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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.git.utils.GitFileUtils;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.StoredConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

import com.google.gson.Gson;

import io.restassured.response.Response;

/**
 * The IDE's git operations use remote repositories only: an address on the server's own file system
 * is answered 400 wherever a developer can give one - a clone, a share, a project's dependency, a
 * fetch or push URL - and a repository whose stored remote is such an address connects to nothing.
 */
class GitRemoteRepositoryIT extends IntegrationTest {

    private static final String DEVELOPER = "git-developer";
    private static final String PASSWORD = "git-developer-password";
    private static final String WORKSPACE = "workspace";
    private static final String GIT = "/services/ide/git/" + WORKSPACE;
    private static final String WORKSPACE_PATH = IRepositoryStructure.PATH_USERS + "/" + DEVELOPER + "/" + WORKSPACE + "/";
    /** A repository on the server, which no developer cloned. */
    private static final String ON_SERVER = "git-on-server";
    private static final String CLONED = "git-cloned";
    private static final String REFUSAL = " must be the address of a remote git repository";

    @TempDir
    Path tempDir;

    @Autowired
    private IRepository repository;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    private GitTestServer server;

    private String serverPath;

    @BeforeEach
    void developerAndRepositories() throws Exception {
        securityUtil.ensureRole("DEVELOPER");
        securityUtil.ensureUserInDefaultTenant(DEVELOPER, PASSWORD, "DEVELOPER");
        server = new GitTestServer(tempDir);
        serverPath = server.createRepository(ON_SERVER, project(ON_SERVER, ""))
                           .toString();
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    @Test
    void cloneRefusesAnAddressOnTheServer() {
        for (String address : List.of(serverPath, serverPath.replace(".git", ""), "file://" + serverPath, "file:" + serverPath)) {
            Response response = post("/clone", Map.of("repository", address, "branch", "master"));

            assertRefused(response, "The repository address" + REFUSAL);
            assertNotCloned(ON_SERVER);
        }
    }

    @Test
    void cloneRefusesAnAddressOnTheServerInADependency() throws Exception {
        server.createRepository(CLONED, project(CLONED, dependencyOn(serverPath)));

        Response response = post("/clone", Map.of("repository", server.url(CLONED), "branch", "master"));

        assertRefused(response, "The address of the dependency [" + ON_SERVER + "] of project [" + CLONED + "]" + REFUSAL);
        assertNotCloned(ON_SERVER);
    }

    @Test
    void cloneTakesARemoteDependency() throws Exception {
        server.createRepository(CLONED, project(CLONED, dependencyOn(server.url(ON_SERVER))));

        cloneProject();

        assertTrue(repository.hasResource(WORKSPACE_PATH + ON_SERVER + "/index.html"));
    }

    @Test
    void updateDependenciesRefusesAnAddressOnTheServer() {
        project(CLONED, dependencyOn("file://" + serverPath)).forEach(
                (path, content) -> repository.createResource(WORKSPACE_PATH + path, content.getBytes(StandardCharsets.UTF_8)));

        Response response = post("/" + CLONED + "/uppdate-dependencies", Map.of());

        assertRefused(response, "The address of the dependency [" + ON_SERVER + "] of project [" + CLONED + "]" + REFUSAL);
        assertNotCloned(ON_SERVER);
    }

    @Test
    void shareRefusesAnAddressOnTheServer() {
        project(CLONED, "").forEach(
                (path, content) -> repository.createResource(WORKSPACE_PATH + path, content.getBytes(StandardCharsets.UTF_8)));

        Response response = post("/" + CLONED + "/share", Map.of("repository", serverPath, "branch", "master", "commitMessage", "share",
                "username", "it", "password", "", "email", "it@example.com"));

        assertRefused(response, "The repository address" + REFUSAL);
        assertNull(gitFolder(ON_SERVER));
        assertTrue(repository.hasResource(WORKSPACE_PATH + CLONED + "/index.html"));
    }

    @Test
    void theFetchAndPushUrlsRefuseAnAddressOnTheServer() throws Exception {
        server.createRepository(CLONED, project(CLONED, ""));
        cloneProject();

        assertRefused(post("/" + CLONED + "/fetch-url", Map.of("url", serverPath)), "The fetch URL" + REFUSAL);
        assertRefused(post("/" + CLONED + "/push-url", Map.of("url", "file://" + serverPath)), "The push URL" + REFUSAL);

        Response urls = asDeveloper("GET", "/" + CLONED + "/origin-urls", null);
        assertEquals(200, urls.statusCode(), urls.asString());
        assertEquals(server.url(CLONED), urls.jsonPath()
                                             .getString("fetchUrl"));
        assertEquals(server.url(CLONED), urls.jsonPath()
                                             .getString("pushUrl"));
    }

    @Test
    void aRepositoryWithAStoredRemoteOnTheServerConnectsToNothing() throws Exception {
        server.createRepository(CLONED, project(CLONED, ""));
        cloneProject();
        assertEquals(200, post("/" + CLONED + "/pull", credentials()).statusCode());
        try (Git git = Git.open(gitFolder(CLONED))) {
            StoredConfig config = git.getRepository()
                                     .getConfig();
            config.setString("remote", "origin", "url", serverPath);
            config.save();
        }

        String refusal = "The remote of the repository" + REFUSAL;
        assertRefused(post("/" + CLONED + "/pull", credentials()), refusal);
        assertRefused(post("/" + CLONED + "/push", credentials()), refusal);
        assertRefused(asDeveloper("GET", "/" + CLONED + "/branches/remote", null), refusal);
        assertRefused(post("/" + CLONED + "/branches/remote/feature", credentials()), refusal);
        assertRefused(asDeveloper("DELETE", "/" + CLONED + "/branches/remote/feature", credentials()), refusal);
        try (Git git = Git.open(gitFolder(CLONED))) {
            assertNull(git.getRepository()
                          .resolve("FETCH_HEAD:" + ON_SERVER));
        }
    }

    private static Map<String, String> project(String name, String dependencies) {
        return Map.of(name + "/project.json", "{\"guid\": \"" + name + "\", \"dependencies\": [" + dependencies + "]}",
                name + "/index.html", "<p>" + name + "</p>");
    }

    private static String dependencyOn(String url) {
        return new Gson().toJson(Map.of("guid", ON_SERVER, "type", "git", "url", url, "branch", "master"));
    }

    private static Map<String, Object> credentials() {
        return Map.of("username", "it", "password", "", "email", "it@example.com", "branch", "master");
    }

    private void cloneProject() {
        Response response = post("/clone", Map.of("repository", server.url(CLONED), "branch", "master"));
        assertEquals(200, response.statusCode(), response.asString());
        assertTrue(repository.hasResource(WORKSPACE_PATH + CLONED + "/index.html"));
        assertNotNull(gitFolder(CLONED));
    }

    private void assertNotCloned(String name) {
        assertNull(gitFolder(name));
        assertFalse(repository.hasCollection(WORKSPACE_PATH + name));
    }

    private static File gitFolder(String name) {
        return GitFileUtils.getGitDirectoryByRepositoryName(DEVELOPER, WORKSPACE, name);
    }

    private Response post(String path, Map<String, ?> body) {
        return asDeveloper("POST", path, body);
    }

    private Response asDeveloper(String method, String path, Map<String, ?> body) {
        return restAssuredExecutor.executeWithResult(() -> body == null ? given().request(method, GIT + path)
                : given().contentType("application/json")
                         .body(new Gson().toJson(body))
                         .request(method, GIT + path),
                "localhost", DEVELOPER, PASSWORD);
    }

    private static void assertRefused(Response response, String message) {
        assertEquals(400, response.statusCode(), response.asString());
        response.then()
                .body("message", containsString(message));
    }
}
