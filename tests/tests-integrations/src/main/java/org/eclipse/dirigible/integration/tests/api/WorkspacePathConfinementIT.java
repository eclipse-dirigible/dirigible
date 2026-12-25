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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.callable.CallableResultAndNoException;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.response.Response;

/**
 * A developer reaches only the workspaces under their own user folder: the workspace and project
 * names a request carries are single folder names, a path stays inside its project, and an imported
 * archive is written only where it was asked to go - or not at all. Each case is driven by a user
 * holding nothing but {@code DEVELOPER}, against another user's ({@code admin}'s) project.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class WorkspacePathConfinementIT extends IntegrationTest {

    private static final String DEVELOPER = "confined-developer";
    private static final String PASSWORD = "confined-developer-password";
    private static final String WORKSPACE = "workspace";
    private static final String OWN_PROJECT = "own-project";
    private static final String OTHER_PROJECT = "admins-project";
    private static final String OWN = IRepositoryStructure.PATH_USERS + "/" + DEVELOPER + "/" + WORKSPACE + "/" + OWN_PROJECT;
    private static final String OTHERS = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + OTHER_PROJECT;
    private static final String SECRET = "admin's unpublished source";
    /** The import limits, set through the configuration by their keys. */
    private static final String MAX_UNCOMPRESSED_SIZE = "DIRIGIBLE_REPOSITORY_IMPORT_MAX_UNCOMPRESSED_SIZE";
    private static final String MAX_ENTRIES = "DIRIGIBLE_REPOSITORY_IMPORT_MAX_ENTRIES";
    private static final String INTENT = """
            name: confined
            entities:
              - name: Ticket
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @BeforeEach
    void developerAndTwoProjects() {
        securityUtil.ensureRole("DEVELOPER");
        securityUtil.ensureUserInDefaultTenant(DEVELOPER, PASSWORD, "DEVELOPER");
        repository.createResource(OWN + "/readme.txt", "mine".getBytes(StandardCharsets.UTF_8), false, "text/plain", true);
        repository.createResource(OWN + "/sub/keep.txt", "mine".getBytes(StandardCharsets.UTF_8), false, "text/plain", true);
        repository.createResource(OTHERS + "/secret.txt", SECRET.getBytes(StandardCharsets.UTF_8), false, "text/plain", true);
        repository.createResource(OTHERS + "/app.intent", INTENT.getBytes(StandardCharsets.UTF_8), false, "text/plain", true);
    }

    @Test
    void copyRefusesASourceWorkspaceOutsideTheCallersOwn() {
        Response response =
                asDeveloper(() -> copy("/" + OTHER_PROJECT + "/secret.txt", "/" + OWN_PROJECT + "/", "../admin/workspace", WORKSPACE));

        assertRefused(response, "Workspace name [../admin/workspace] must be a single folder name");
        assertFalse(repository.hasResource(OWN + "/secret.txt"));
    }

    @Test
    void copyRefusesATargetWorkspaceOutsideTheCallersOwn() {
        Response intoAnotherUser =
                asDeveloper(() -> copy("/" + OWN_PROJECT + "/readme.txt", "/" + OTHER_PROJECT + "/", WORKSPACE, "../admin/workspace"));
        Response intoTheRegistry =
                asDeveloper(() -> copy("/" + OWN_PROJECT + "/readme.txt", "/" + OTHER_PROJECT + "/", WORKSPACE, "../../registry/public"));

        assertRefused(intoAnotherUser, "Workspace name [../admin/workspace]");
        assertRefused(intoTheRegistry, "Workspace name [../../registry/public]");
        assertFalse(repository.hasResource(OTHERS + "/readme.txt"));
        assertFalse(repository.hasResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + OTHER_PROJECT + "/readme.txt"));
    }

    @Test
    void copyRefusesASourcePathThatClimbsOutOfItsProject() {
        Response response = asDeveloper(() -> copy("/" + OWN_PROJECT + "/../../../admin/workspace/" + OTHER_PROJECT + "/secret.txt",
                "/" + OWN_PROJECT + "/sub/", WORKSPACE, WORKSPACE));

        assertRefused(response, "points outside its project or folder");
        assertFalse(repository.hasResource(OWN + "/sub/secret.txt"));
    }

    @Test
    void copyInsideTheCallersOwnWorkspaceStillWorks() {
        Response response = asDeveloper(() -> copy("/" + OWN_PROJECT + "/readme.txt", "/" + OWN_PROJECT + "/sub/", WORKSPACE, WORKSPACE));

        assertEquals(201, response.statusCode(), response.asString());
        assertTrue(repository.hasResource(OWN + "/sub/readme.txt"));
    }

    @Test
    void intentGenerateRefusesAPathOutsideTheProject() {
        Response response = asDeveloper(() -> given().queryParam("workspace", WORKSPACE)
                                                     .queryParam("project", OWN_PROJECT)
                                                     .queryParam("path", "../../../admin/workspace/" + OTHER_PROJECT + "/app.intent")
                                                     .post("/services/ide/intent/generate"));

        assertRefused(response, "points outside its project or folder");
        assertFalse(repository.hasResource(OWN + "/confined.model"));
    }

    @Test
    void intentGenerateRefusesAWorkspaceOrProjectOutsideTheCallersOwn() {
        Response workspace = asDeveloper(() -> given().queryParam("workspace", "../admin/workspace")
                                                      .queryParam("project", OTHER_PROJECT)
                                                      .queryParam("path", "app.intent")
                                                      .post("/services/ide/intent/generate"));
        Response project = asDeveloper(() -> given().queryParam("workspace", WORKSPACE)
                                                    .queryParam("project", "../../admin/workspace/" + OTHER_PROJECT)
                                                    .queryParam("path", "app.intent")
                                                    .post("/services/ide/intent/generate"));

        assertRefused(workspace, "Workspace name [../admin/workspace]");
        assertRefused(project, "Project name [../../admin/workspace/" + OTHER_PROJECT + "]");
        assertFalse(repository.hasResource(OTHERS + "/confined.model"));
    }

    @Test
    void modelGenerationRefusesAPathOutsideTheProject() {
        Response response = asDeveloper(() -> given().contentType("application/json")
                                                     .queryParam("path", "../../../admin/workspace/" + OTHER_PROJECT + "/secret.txt")
                                                     .body("{\"template\":\"template-application-dao-java/template/template.js\",\"parameters\":{}}")
                                                     .post("/services/ide/generate/model/" + WORKSPACE + "/" + OWN_PROJECT));

        assertRefused(response, "points outside its project or folder");
    }

    @Test
    void linkingAProjectToAServerPathIsNotOffered() {
        Response response = asDeveloper(() -> given().contentType("application/json")
                                                     .body("{\"sources\":[\"/linked\"],\"target\":\"/tmp\",\"sourceWorkspace\":\"workspace\","
                                                             + "\"targetWorkspace\":\"workspace\"}")
                                                     .post("/services/ide/workspace/" + WORKSPACE + "/linkProject"));

        assertEquals(404, response.statusCode(), response.asString());
        assertFalse(Files.exists(internal(IRepositoryStructure.PATH_USERS + "/" + DEVELOPER + "/" + WORKSPACE + "/linked"),
                LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    void zipImportRefusesAnEntryOutsideTheTargetFolderBeforeWritingAnything() throws IOException {
        byte[] archive = zipOf("ok.txt", "../../escaped.txt");

        Response response =
                asDeveloper(() -> upload("/services/ide/transport/zipimport/" + WORKSPACE + "/" + OWN_PROJECT + "/sub", archive));

        assertRefused(response, "The archive entry [../../escaped.txt] points outside the folder it is imported into");
        assertFalse(repository.hasResource(OWN + "/sub/ok.txt"));
        assertFalse(repository.hasResource(IRepositoryStructure.PATH_USERS + "/" + DEVELOPER + "/" + WORKSPACE + "/escaped.txt"));
    }

    @Test
    void projectImportRefusesAnEntryOutsideTheWorkspaceBeforeWritingAnything() throws IOException {
        byte[] archive = zipOf("slipped/ok.txt", "slipped/../../escaped.txt");

        Response response = asDeveloper(() -> upload("/services/ide/transport/project/" + WORKSPACE, archive));

        assertRefused(response, "The archive entry [slipped/../../escaped.txt]");
        assertFalse(repository.hasCollection(IRepositoryStructure.PATH_USERS + "/" + DEVELOPER + "/" + WORKSPACE + "/slipped"));
        assertFalse(repository.hasResource(IRepositoryStructure.PATH_USERS + "/" + DEVELOPER + "/escaped.txt"));
    }

    @Test
    void importsRefuseAFileThatIsNotAZipArchive() {
        byte[] text = "just text".getBytes(StandardCharsets.UTF_8);

        Response zipImport = asDeveloper(() -> upload("/services/ide/transport/zipimport/" + WORKSPACE + "/" + OWN_PROJECT + "/sub", text));
        Response projectImport = asDeveloper(() -> upload("/services/ide/transport/project/" + WORKSPACE, text));

        assertRefused(zipImport, "not a zip archive");
        assertRefused(projectImport, "not a zip archive");
    }

    @Test
    void aValidZipIsStillImported() throws IOException {
        byte[] archive = zipOf("a/b.txt");

        Response response =
                asDeveloper(() -> upload("/services/ide/transport/zipimport/" + WORKSPACE + "/" + OWN_PROJECT + "/sub", archive));

        assertEquals(200, response.statusCode(), response.asString());
        assertTrue(repository.hasResource(OWN + "/sub/a/b.txt"));
    }

    @Test
    void fileImportRefusesAFolderLinkedOutsideTheProject() throws IOException {
        Path outside = Files.createTempDirectory("confinement-it");
        Files.createSymbolicLink(internal(OWN + "/elsewhere"), outside);

        Response response = asDeveloper(() -> given().multiPart("file", "planted.txt", "planted".getBytes(StandardCharsets.UTF_8))
                                                     .post("/services/ide/transport/fileimport/" + WORKSPACE + "/" + OWN_PROJECT
                                                             + "/elsewhere"));

        assertRefused(response, "resolves outside the folder of project [" + OWN_PROJECT + "]");
        assertFalse(Files.exists(outside.resolve("planted.txt")));
    }

    @Test
    void projectImportIntoAPathRefusesOneOutsideTheCallersWorkspaces() throws IOException {
        byte[] archive = zipOf("planted/planted.txt");

        Response anotherUser = asDeveloper(
                () -> upload("/services/ide/transport/project?path=" + IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE, archive));
        Response theRegistry =
                asDeveloper(() -> upload("/services/ide/transport/project?path=" + IRepositoryStructure.PATH_REGISTRY_PUBLIC, archive));

        assertRefused(anotherUser, "is not inside one of your workspaces");
        assertRefused(theRegistry, "is not inside one of your workspaces");
        assertFalse(repository.hasResource(IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/planted/planted.txt"));
        assertFalse(repository.hasResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/planted/planted.txt"));
    }

    @Test
    void projectImportIntoAPathOfTheCallersOwnWorkspaceStillWorks() throws IOException {
        byte[] archive = zipOf("imported/a.txt");
        String workspacePath = IRepositoryStructure.PATH_USERS + "/" + DEVELOPER + "/" + WORKSPACE;

        Response response = asDeveloper(() -> upload("/services/ide/transport/project?path=" + workspacePath, archive));

        assertEquals(200, response.statusCode(), response.asString());
        assertTrue(repository.hasResource(workspacePath + "/imported/a.txt"));
    }

    @Test
    void snapshotImportIsForAdministratorsOnly() throws IOException {
        byte[] byDeveloper = zipOf("snapshot-by-developer/a.txt");
        byte[] byAdministrator = zipOf("snapshot-by-administrator/a.txt");

        Response developer = asDeveloper(() -> upload("/services/ide/transport/snapshot", byDeveloper));
        Response administrator = restAssuredExecutor.executeWithResult(() -> upload("/services/ide/transport/snapshot", byAdministrator));

        assertEquals(403, developer.statusCode(), developer.asString());
        assertFalse(repository.hasResource("/snapshot-by-developer/a.txt"));
        assertEquals(200, administrator.statusCode(), administrator.asString());
        assertTrue(repository.hasResource("/snapshot-by-administrator/a.txt"));
    }

    @Test
    void zipImportRefusesAnArchiveThatExpandsBeyondTheLimit() throws IOException {
        byte[] archive = zipOf(Map.of("small.txt", new byte[10], "large.bin", new byte[4096]));

        Response response = withConfiguration(MAX_UNCOMPRESSED_SIZE, "1024",
                () -> asDeveloper(() -> upload("/services/ide/transport/zipimport/" + WORKSPACE + "/" + OWN_PROJECT + "/sub", archive)));

        assertRefused(response, "The archive expands to more than 1024 bytes, the most " + MAX_UNCOMPRESSED_SIZE + " allows");
        assertFalse(repository.hasResource(OWN + "/sub/small.txt"));
        assertFalse(repository.hasResource(OWN + "/sub/large.bin"));
    }

    @Test
    void zipImportRefusesAnArchiveWithMoreEntriesThanTheLimit() throws IOException {
        byte[] archive = zipOf("one.txt", "two.txt", "three.txt");

        Response response = withConfiguration(MAX_ENTRIES, "2",
                () -> asDeveloper(() -> upload("/services/ide/transport/zipimport/" + WORKSPACE + "/" + OWN_PROJECT + "/sub", archive)));

        assertRefused(response, "The archive has more than 2 entries, the most " + MAX_ENTRIES + " allows");
        assertFalse(repository.hasResource(OWN + "/sub/one.txt"));
    }

    @Test
    void fileGenerationRefusesATemplateOutsideTheRegistry() {
        repository.createResource(OTHERS + "/template.json", descriptorOf("/any/file.txt", "refused.txt"), false, "application/json", true);

        Response response = asDeveloper(() -> generateFile("../../users/admin/" + WORKSPACE + "/" + OTHER_PROJECT + "/template.json"));

        assertRefused(response, "points outside its project or folder");
    }

    @Test
    void fileGenerationRefusesATemplateSourceOutsideTheRegistry() throws IOException {
        Path outside = internal("/").resolveSibling("outside-the-root.txt");
        Files.writeString(outside, SECRET);
        try {
            for (String location : List.of("/../../users/admin/" + WORKSPACE + "/" + OTHER_PROJECT + "/secret.txt",
                    "/../../../outside-the-root.txt")) {
                repository.createResource(OWN + "/template.json", descriptorOf(location, "refused.txt"), false, "application/json", true);

                Response response = asDeveloper(() -> generateFile(OWN_PROJECT + "/template.json"));

                assertRefused(response, "points outside its project or folder");
                assertFalse(repository.hasResource(OWN + "/refused.txt"));
            }
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void fileGenerationFromAPublishedTemplateStillWorks() {
        repository.createResource(OWN + "/template.json", descriptorOf("/" + OWN_PROJECT + "/sub/../readme.txt", "copied.txt"), false,
                "application/json", true);

        Response response = asDeveloper(() -> generateFile(OWN_PROJECT + "/template.json"));

        assertEquals(201, response.statusCode(), response.asString());
        assertEquals("mine", new String(repository.getResource(OWN + "/copied.txt")
                                                  .getContent(),
                StandardCharsets.UTF_8));
    }

    @Test
    void intentGenerateRefusesANameThatLeadsOutsideTheProject() {
        String planted = "../../../admin/" + WORKSPACE + "/" + OTHER_PROJECT + "/planted";
        for (String intent : List.of(INTENT.replace("name: confined", "name: " + planted),
                INTENT + "forms:\n  - { name: " + planted + ", forEntity: Ticket, fields: [id] }\n")) {
            repository.createResource(OWN + "/app.intent", intent.getBytes(StandardCharsets.UTF_8), false, "text/plain", true);

            Response response = asDeveloper(() -> given().queryParam("workspace", WORKSPACE)
                                                         .queryParam("project", OWN_PROJECT)
                                                         .queryParam("path", "app.intent")
                                                         .post("/services/ide/intent/generate"));

            assertEquals(422, response.statusCode(), response.asString());
            assertFalse(repository.getCollection(OTHERS)
                                  .getResourcesNames()
                                  .stream()
                                  .anyMatch(name -> name.startsWith("planted")));
        }
    }

    private static byte[] descriptorOf(String location, String target) {
        return ("{\"name\":\"copy\",\"sources\":[{\"location\":\"" + location + "\",\"action\":\"copy\",\"rename\":\"" + target
                + "\"}],\"parameters\":[]}").getBytes(StandardCharsets.UTF_8);
    }

    private static Response generateFile(String template) {
        return given().contentType("application/json")
                      .body("{\"template\":\"" + template + "\",\"parameters\":{}}")
                      .post("/services/ide/generate/file/" + WORKSPACE + "/" + OWN_PROJECT + "/requested.txt");
    }

    private static Response withConfiguration(String key, String value, Supplier<Response> request) {
        Configuration.set(key, value);
        try {
            return request.get();
        } finally {
            Configuration.remove(key);
        }
    }

    private Response copy(String source, String target, String sourceWorkspace, String targetWorkspace) {
        return given().contentType("application/json")
                      .body("{\"sources\":[\"" + source + "\"],\"target\":\"" + target + "\",\"sourceWorkspace\":\"" + sourceWorkspace
                              + "\",\"targetWorkspace\":\"" + targetWorkspace + "\"}")
                      .post("/services/ide/workspace/" + WORKSPACE + "/copy");
    }

    private static Response upload(String url, byte[] content) {
        return given().multiPart("file", "upload.zip", content, "application/zip")
                      .post(url);
    }

    private Response asDeveloper(CallableResultAndNoException<Response> request) {
        return restAssuredExecutor.executeWithResult(request, "localhost", DEVELOPER, PASSWORD);
    }

    private static void assertRefused(Response response, String message) {
        assertEquals(400, response.statusCode(), response.asString());
        response.then()
                .body("message", containsString(message));
    }

    private Path internal(String repositoryPath) {
        return Paths.get(repository.getInternalResourcePath(repositoryPath));
    }

    private static byte[] zipOf(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, byte[]> entry : new TreeMap<>(entries).entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] zipOf(String... entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (String entry : entries) {
                zip.putNextEntry(new ZipEntry(entry));
                zip.write(("content of " + entry).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
