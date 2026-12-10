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

import java.nio.charset.StandardCharsets;

import org.eclipse.dirigible.components.engine.web.exposure.ExposeManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectDeployer;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * What the web endpoint serves of a project follows the project's stored {@code web.json} artefact
 * (#9262): its restriction holds when the process that registered it is gone, and a
 * {@code web.json} that cannot be read refuses the whole project and says so, instead of
 * restricting nothing.
 * <p>
 * The restart is replayed, not performed: the projects a process has registered are forgotten, as a
 * new process starts without them, while the artefacts and the files stay as they are. The test
 * framework drops the databases whenever an application context closes, so no test here can start
 * twice on one SystemDB; what the synchronizer does when it is created is covered by its unit test.
 */
class WebJsonRestrictionIT extends IntegrationTest {

    private static final String PROJECT = "web-json-restriction-it";

    /** A project that never had a readable {@code web.json}. */
    private static final String NEVER_READABLE_PROJECT = "web-json-never-readable-it";

    private static final String PROBLEMS = "/services/ide/problems";

    private static final String READABLE_WEB_JSON = "{ \"exposes\": [ \"ui\" ] }";

    /**
     * Cut off in the middle of its list, so it cannot be read as a {@code web.json} exposing nothing.
     */
    private static final String UNREADABLE_WEB_JSON = "{ \"exposes\": [ \"ui\"";

    private static final String NOT_EXPOSED = "Requested resource is not exposed.";

    private static final String WEB_JSON_UNREADABLE = "Nothing of this project is served, because its web.json cannot be read.";

    @Autowired
    private ProjectDeployer projectDeployer;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void the_restriction_of_a_web_json_outlives_the_process_that_registered_it() {
        projectDeployer.deploy("WebJsonRestrictionIT/" + PROJECT);
        assertOnlyTheExposedFolderIsServed(PROJECT);

        forgetRegisteredProjectsAsARestartDoes();
        synchronizationProcessor.forceProcessSynchronizers();
        assertOnlyTheExposedFolderIsServed(PROJECT);
    }

    @Test
    void only_the_web_json_in_the_project_folder_is_the_projects() {
        projectDeployer.deploy("WebJsonRestrictionIT/" + PROJECT);
        // a library's web.json without an exposes list, and a file of that name that is no web.json
        write(PROJECT, "ui/vendor/web.json", "{}");
        write(PROJECT, "data/web.json", "[ \"data\" ]");
        synchronizationProcessor.forceProcessSynchronizers();

        assertOnlyTheExposedFolderIsServed(PROJECT);
        assertReportedProblems(PROJECT, 0);
    }

    @Test
    void a_web_json_that_cannot_be_read_refuses_its_project_and_reports_it() {
        // never readable: published that way
        write(NEVER_READABLE_PROJECT, "web.json", UNREADABLE_WEB_JSON);
        write(NEVER_READABLE_PROJECT, "ui/index.html", "<html><body>never readable</body></html>");
        write(NEVER_READABLE_PROJECT, "data/customers.csv", "CUSTOMER_ID\n1\n");
        // readable first, then broken by an edit
        projectDeployer.deploy("WebJsonRestrictionIT/" + PROJECT);
        assertOnlyTheExposedFolderIsServed(PROJECT);
        write(PROJECT, "web.json", UNREADABLE_WEB_JSON);
        synchronizationProcessor.forceProcessSynchronizers();

        assertNothingIsServedAndTheProblemIsReported(NEVER_READABLE_PROJECT);
        assertNothingIsServedAndTheProblemIsReported(PROJECT);

        forgetRegisteredProjectsAsARestartDoes();
        synchronizationProcessor.forceProcessSynchronizers();
        assertNothingIsServedAndTheProblemIsReported(NEVER_READABLE_PROJECT);
        assertNothingIsServedAndTheProblemIsReported(PROJECT);

        // fixing the file serves the project by its paths again and takes the problem back
        write(PROJECT, "web.json", READABLE_WEB_JSON);
        synchronizationProcessor.forceProcessSynchronizers();
        assertOnlyTheExposedFolderIsServed(PROJECT);
        assertReportedProblems(PROJECT, 0);
        assertNothingIsServedAndTheProblemIsReported(NEVER_READABLE_PROJECT);
    }

    private void assertOnlyTheExposedFolderIsServed(String project) {
        restAssuredExecutor.execute(() -> {
            given().when()
                   .get(web(project, "ui/index.html"))
                   .then()
                   .statusCode(200);

            given().when()
                   .get(web(project, "data/customers.csv"))
                   .then()
                   .statusCode(403)
                   .body(containsString(NOT_EXPOSED));
        });
    }

    private void assertNothingIsServedAndTheProblemIsReported(String project) {
        restAssuredExecutor.execute(() -> {
            given().when()
                   .get(web(project, "ui/index.html"))
                   .then()
                   .statusCode(403)
                   .body(containsString(WEB_JSON_UNREADABLE));

            given().when()
                   .get(web(project, "data/customers.csv"))
                   .then()
                   .statusCode(403)
                   .body(containsString(WEB_JSON_UNREADABLE));
        });
        assertReportedProblems(project, 1);
    }

    /**
     * Asserts how many entries the Problems view lists for the project's {@code web.json}.
     */
    private void assertReportedProblems(String project, int expected) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PROBLEMS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location == '/" + project + "/web.json' }.size()", equalTo(expected)));
    }

    private void write(String project, String path, String content) {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + project + "/" + path,
                content.getBytes(StandardCharsets.UTF_8), false, "text/plain", true);
    }

    private static String web(String project, String path) {
        return "/services/web/" + project + "/" + path;
    }

    /**
     * A new process has registered no project; the stored artefacts and the files are untouched.
     */
    private static void forgetRegisteredProjectsAsARestartDoes() {
        ExposeManager.unregisterProject(PROJECT);
        ExposeManager.unregisterProject(NEVER_READABLE_PROJECT);
    }
}
