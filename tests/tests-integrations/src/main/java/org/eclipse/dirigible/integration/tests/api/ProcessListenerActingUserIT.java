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
import static org.hamcrest.Matchers.hasItem;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectUtil;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.restassured.http.ContentType;

/**
 * A client listener after an asynchronous step acts for the process's user, in their language, as a
 * service step does (#9694). The step after the boundary runs on the job executor, where no request
 * carries a user: the class execution listener and the class task listener of the user task it
 * creates used to run as nobody, in the default language. A process started by a user working in bg
 * now runs both for that user, in bg - the user and the language the platform also stamps on the
 * events their writes raise.
 */
class ProcessListenerActingUserIT extends IntegrationTest {

    private static final String PROJECT = "ProcessListenerActingUserIT";
    private static final String PROCESS = "listener-acting-user";
    /** Who starts the process, in bg: the IT's default user. */
    private static final String STARTER = "admin";

    private static final long ASSERTION_TIMEOUT_SECONDS = 60;

    @Autowired
    private IRepository repository;

    @Autowired
    private ProjectUtil projectUtil;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void listenersAfterAnAsynchronousStepActForTheStarterInTheirLanguage() {
        ClientJavaProjectDeployer.deploy(repository, projectUtil, synchronizationProcessor, PROJECT, PROJECT);

        String body = "{\"processDefinitionKey\":\"" + PROCESS + "\",\"businessKey\":\"" + PROCESS + "\",\"parameters\":\"{}\"}";
        String instanceId = restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                               .header("Accept-Language", "bg")
                                                                               .body(body)
                                                                               .when()
                                                                               .post("/services/bpm/bpm-processes/instance")
                                                                               .then()
                                                                               .statusCode(200)
                                                                               .extract()
                                                                               .asString());

        assertVariable(instanceId, "executionListenerUser", STARTER);
        assertVariable(instanceId, "executionListenerLanguage", "bg");
        assertVariable(instanceId, "taskListenerUser", STARTER);
        assertVariable(instanceId, "taskListenerLanguage", "bg");
    }

    private void assertVariable(String instanceId, String name, String expectedValue) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/instance/" + instanceId + "/variables")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("name", hasItem(name))
                                                 .body("find { it.name == '" + name + "' }.value", equalTo(expectedValue)),
                ASSERTION_TIMEOUT_SECONDS);
    }
}
