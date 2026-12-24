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
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.git.utils.GitFileUtils;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.transport.Daemon;
import org.eclipse.jgit.transport.DaemonClient;
import org.eclipse.jgit.transport.resolver.FileResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

import com.google.gson.Gson;

import io.restassured.response.Response;

/**
 * The IDE's git operations work on the repositories of the caller's own workspace: a repository
 * name is a single folder name wherever a request carries one - in the body, in the address, or
 * derived from the address of a remote repository. Driven by a user holding nothing but
 * {@code DEVELOPER}, next to a repository {@code admin} has cloned.
 */
class GitRepositoryNameIT extends IntegrationTest {

    private static final String DEVELOPER = "git-name-developer";
    private static final String PASSWORD = "git-name-developer-password";
    private static final String WORKSPACE = "workspace";
    private static final String GIT = "/services/ide/git/" + WORKSPACE;
    private static final String WORKSPACE_PATH = IRepositoryStructure.PATH_USERS + "/" + DEVELOPER + "/" + WORKSPACE + "/";
    /** The repository of admin, and the names that resolve to it from the developer's workspace. */
    private static final String THEIRS = "git-name-theirs";
    private static final List<String> FOREIGN_NAMES =
            List.of("../../admin/workspace/" + THEIRS, "../" + WORKSPACE + "/../../admin/workspace/" + THEIRS);
    /** The developer's repository; its name has a dot, and its one project another name. */
    private static final String OURS = "git-name.ours";
    private static final String OUR_PROJECT = "git-name-project";
    private static final String PAGE = "/index.html";
    private static final String REFUSAL = "must be a single folder name";

    @TempDir
    Path remotes;

    @Autowired
    private IRepository repository;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    private Daemon server;

    @BeforeEach
    void aRepositoryOfEachUser() throws Exception {
        securityUtil.ensureRole("DEVELOPER");
        securityUtil.ensureUserInDefaultTenant(DEVELOPER, PASSWORD, "DEVELOPER");
        server = new Daemon(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        server.setRepositoryResolver(new FileResolver<DaemonClient>(remotes.toFile(), true));
        server.getService("git-receive-pack")
              .setEnabled(true);
        server.start();

        createRemote(THEIRS, THEIRS);
        File theirs = GitFileUtils.createGitDirectory("admin", WORKSPACE, url(THEIRS));
        Git.cloneRepository()
           .setURI(url(THEIRS))
           .setDirectory(theirs)
           .call()
           .close();
        write(theirs.toPath()
                    .resolve(THEIRS + PAGE),
                "not committed yet");
        commitToRemote(THEIRS, THEIRS + "/later.html");

        createRemote(OURS, OUR_PROJECT);
        assertOk(post("/clone", Map.of("repository", url(OURS), "branch", "master")));
    }

    @AfterEach
    void stopServer() {
        server.stop();
    }

    @Test
    void aNameInTheBodyIsASingleFolderName() throws Exception {
        List<Executable> checks = new ArrayList<>();
        for (String name : FOREIGN_NAMES) {
            for (String operation : List.of("/pull", "/reset", "/push")) {
                String before = theirState();
                Response response = post(operation, projects(name));
                String after = theirState();
                checks.add(() -> assertRefused(operation, response));
                checks.add(() -> assertEquals(before, after, operation));
            }
        }
        assertAll(checks);
    }

    @Test
    void aRefusedNameStopsTheRequestBeforeTheOthersAreTouched() throws Exception {
        Path page = ourFolder().resolve(OUR_PROJECT + PAGE);
        write(page, "mine, not committed yet");
        commitToRemote(OURS, OUR_PROJECT + "/later.html");
        String head = head(ourFolder());

        for (String operation : List.of("/pull", "/push", "/reset")) {
            assertRefused(operation, post(operation, projects(OURS, FOREIGN_NAMES.get(0))));
        }

        assertEquals("mine, not committed yet", Files.readString(page));
        assertEquals(head, head(ourFolder()));
    }

    @Test
    void aNameInTheAddressIsASingleFolderName() throws Exception {
        String before = theirState();
        String name = "/%2e%2e%2f%2e%2e%2fadmin%2fworkspace%2f" + THEIRS;
        String page = "?path=" + THEIRS + PAGE;
        List<Executable> checks = new ArrayList<>();
        for (String route : List.of("", "/branches/local", "/branches/remote", "/unstaged", "/staged", "/origin-urls", "/history",
                "/diff" + page)) {
            Response response = send("GET", name + route, null);
            checks.add(() -> assertEquals(400, response.statusCode(), "GET " + route));
        }
        for (String route : List.of("/pull", "/push", "/reset", "/commit", "/checkout", "/share", "/uppdate-dependencies", "/import",
                "/fetch-url", "/push-url", "/add", "/revert", "/remove", "/branches/local/x", "/branches/remote/x")) {
            Response response = send("POST", name + route, Map.of("branch", "master", "url", url(OURS)));
            checks.add(() -> assertEquals(400, response.statusCode(), "POST " + route));
        }
        for (String route : List.of("/delete?unpublish=false", "/branches/local/x", "/branches/remote/x")) {
            Response response = send("DELETE", name + route, Map.of());
            checks.add(() -> assertEquals(400, response.statusCode(), "DELETE " + route));
        }
        assertAll(checks);
        assertEquals(before, theirState());
    }

    @Test
    void aNameTakenFromARemoteAddressIsASingleFolderName() throws Exception {
        String project = "git-name-shared";
        createProject(project, "");
        List<Executable> checks = new ArrayList<>();
        // the name is what follows the last separator, without .git: "..", "." and nothing
        for (String address : List.of(url(".."), url("."), url(""))) {
            Response clone = post("/clone", Map.of("repository", address, "branch", "master"));
            Response share = post("/" + project + "/share", Map.of("repository", address, "branch", "master", "commitMessage", "share",
                    "username", "it", "password", "", "email", "it@example.com"));
            checks.add(() -> assertRefused("clone " + address, clone));
            checks.add(() -> assertRefused("share " + address, share));
        }
        assertAll(checks);
        assertFalse(repository.hasResource(WORKSPACE_PATH + project + "/project.json"), "the project was changed before the refusal");
        assertTrue(repository.hasResource(WORKSPACE_PATH + project + PAGE));
        assertFalse(Files.exists(ourFolder().resolveSibling(project)));
        assertFalse(Files.exists(ourFolder().getParent()
                                            .resolveSibling(project)));
    }

    @Test
    void aNameTakenFromTheAddressOfADependencyIsASingleFolderName() {
        String project = "git-name-dependent";
        createProject(project, "");
        repository.createResource(WORKSPACE_PATH + project + "/project.json",
                projectJson(project, new Gson().toJson(Map.of("guid", "dependency", "type", "git", "url", url(".."), "branch", "master"))),
                false, "application/json", true);

        assertRefused("dependency", post("/" + project + "/uppdate-dependencies", Map.of()));
    }

    @Test
    void aPathStaysInsideItsRepository() throws Exception {
        String before = theirState();
        String path = "../../../admin/workspace/" + THEIRS + "/" + THEIRS + PAGE;
        for (String inside : List.of(path, OUR_PROJECT + "/../" + path)) {
            Response diff = send("GET", "/" + OURS + "/diff?path=" + inside, null);
            assertNotEquals(200, diff.statusCode(), diff.asString());
            Response history = send("GET", "/" + OURS + "/history?path=" + inside, null);
            assertFalse(history.asString()
                               .contains(THEIRS),
                    history.asString());
            for (String operation : List.of("/add", "/revert", "/remove")) {
                restAssuredExecutor.executeWithResult(() -> given().contentType("application/json")
                                                                   .body(inside)
                                                                   .post(GIT + "/" + OURS + operation),
                        "localhost", DEVELOPER, PASSWORD);
            }
        }
        assertEquals(before, theirState());
        assertEquals("clean", status(ourFolder()));
    }

    @Test
    void aProjectFolderNoOperationTakesDoesNotFailTheListing() throws Exception {
        assumeTrue(File.separatorChar == '/', "a folder name cannot contain a backslash here");
        String folder = "back\\slash";
        commitToRemote(OURS, folder + "/project.json");
        assertOk(post("/pull", projects(OURS)));
        assertOk(post("/" + OURS + "/import", Map.of()));

        Response listing = restAssuredExecutor.executeWithResult(() -> given().get("/services/ide/workspaces/" + WORKSPACE), "localhost",
                DEVELOPER, PASSWORD);

        assertOk(listing);
        assertTrue(listing.jsonPath()
                          .getList("projects.name")
                          .containsAll(List.of(folder, OUR_PROJECT)),
                listing.asString());
    }

    @Test
    void theOperationsWorkOnTheCallersOwnRepository() throws Exception {
        Path page = ourFolder().resolve(OUR_PROJECT + PAGE);

        commitToRemote(OURS, OUR_PROJECT + "/pulled.html");
        assertOk(post("/pull", projects(OURS)));
        assertTrue(Files.exists(ourFolder().resolve(OUR_PROJECT + "/pulled.html")));

        // a repository is found by the name of a project in it, too
        commitToRemote(OURS, OUR_PROJECT + "/pulled-by-project.html");
        assertOk(post("/" + OUR_PROJECT + "/pull", projects(OUR_PROJECT)));
        assertTrue(Files.exists(ourFolder().resolve(OUR_PROJECT + "/pulled-by-project.html")));

        write(page, "changed");
        assertOk(post("/reset", projects(OURS)));
        assertEquals("page of " + OUR_PROJECT, Files.readString(page));

        write(page, "changed again");
        Response diff = send("GET", "/" + OURS + "/diff?path=" + OUR_PROJECT + PAGE, null);
        assertOk(diff);
        assertEquals("changed again", diff.jsonPath()
                                          .getString("modified"));
        assertOk(post("/" + OURS + "/commit", projects(OURS)));
        assertOk(post("/push", projects(OURS)));
        assertEquals(head(ourFolder()), head(remotes.resolve(OURS + ".git")));

        for (String route : List.of("", "/branches/local", "/branches/remote", "/unstaged", "/staged", "/origin-urls", "/history")) {
            assertOk(send("GET", "/" + OURS + route, null));
        }
        assertOk(post("/" + OURS + "/branches/local/feature", Map.of()));
        assertOk(post("/" + OURS + "/checkout", Map.of("branch", "feature")));
        assertOk(post("/" + OURS + "/import", Map.of()));
        assertOk(send("DELETE", "/" + OURS + "/delete?unpublish=false", null));
        assertNull(GitFileUtils.getGitDirectoryByRepositoryName(DEVELOPER, WORKSPACE, OURS));
    }

    /** Everything an operation on admin's repository would change, there and at its remote. */
    private String theirState() throws Exception {
        Path theirs = GitFileUtils.getGitDirectoryByRepositoryName("admin", WORKSPACE, THEIRS)
                                  .toPath();
        return String.join("\n", head(theirs), status(theirs), Files.readString(theirs.resolve(THEIRS + PAGE)),
                Files.readString(theirs.resolve(".git/config")), head(remotes.resolve(THEIRS + ".git")));
    }

    private static Path ourFolder() {
        return GitFileUtils.getGitDirectoryByRepositoryName(DEVELOPER, WORKSPACE, OURS)
                           .toPath();
    }

    private static String head(Path folder) throws IOException {
        try (Git git = Git.open(folder.toFile())) {
            return git.getRepository()
                      .resolve("refs/heads/master")
                      .getName();
        }
    }

    private static String status(Path folder) throws IOException, GitAPIException {
        try (Git git = Git.open(folder.toFile())) {
            var status = git.status()
                            .call();
            return status.isClean() ? "clean" : "uncommitted " + status.getUncommittedChanges() + ", untracked " + status.getUntracked();
        }
    }

    private void createRemote(String name, String project) throws IOException, GitAPIException {
        Path bare = remotes.resolve(name + ".git");
        Path work = remotes.resolve("work-" + name);
        Git.init()
           .setBare(true)
           .setDirectory(bare.toFile())
           .setInitialBranch("master")
           .call()
           .close();
        write(work.resolve(project + "/project.json"), new String(projectJson(project, ""), StandardCharsets.UTF_8));
        write(work.resolve(project + PAGE), "page of " + project);
        try (Git git = Git.init()
                          .setDirectory(work.toFile())
                          .setInitialBranch("master")
                          .call()) {
            commitAndPush(git, name);
        }
    }

    private void commitToRemote(String name, String file) throws IOException, GitAPIException {
        Path work = remotes.resolve("work-" + name);
        write(work.resolve(file), "committed later");
        try (Git git = Git.open(work.toFile())) {
            commitAndPush(git, name);
        }
    }

    private void commitAndPush(Git git, String name) throws GitAPIException {
        PersonIdent author = new PersonIdent("it", "it@example.com");
        git.add()
           .addFilepattern(".")
           .call();
        git.commit()
           .setMessage("commit to " + name)
           .setAuthor(author)
           .setCommitter(author)
           .setSign(false)
           .call();
        git.push()
           .setRemote(remotes.resolve(name + ".git")
                             .toString())
           .add("master")
           .call();
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void createProject(String name, String content) {
        repository.createResource(WORKSPACE_PATH + name + PAGE, content.getBytes(StandardCharsets.UTF_8), false, "text/html", true);
    }

    private static byte[] projectJson(String name, String dependencies) {
        return ("{\"guid\": \"" + name + "\", \"dependencies\": [" + dependencies + "]}").getBytes(StandardCharsets.UTF_8);
    }

    private String url(String name) {
        return "git://localhost:" + server.getAddress()
                                          .getPort()
                + "/" + name + ".git";
    }

    private static Map<String, Object> projects(String... names) {
        return Map.of("projects", List.of(names), "username", "it", "password", "", "email", "it@example.com", "branch", "master",
                "commitMessage", "from the IDE", "autoAdd", true, "autoCommit", true);
    }

    private Response post(String path, Map<String, ?> body) {
        return send("POST", path, body);
    }

    private Response send(String method, String path, Map<String, ?> body) {
        return restAssuredExecutor.executeWithResult(() -> body == null ? given().urlEncodingEnabled(false)
                                                                                 .request(method, GIT + path)
                : given().urlEncodingEnabled(false)
                         .contentType("application/json")
                         .body(new Gson().toJson(body))
                         .request(method, GIT + path),
                "localhost", DEVELOPER, PASSWORD);
    }

    private static void assertOk(Response response) {
        assertEquals(200, response.statusCode(), response.asString());
    }

    private static void assertRefused(String request, Response response) {
        assertEquals(400, response.statusCode(), request + ": " + response.asString());
        response.then()
                .body("message", containsString(REFUSAL));
    }
    // temporary: proves the changed-its job of #9742, removed before merge
}
