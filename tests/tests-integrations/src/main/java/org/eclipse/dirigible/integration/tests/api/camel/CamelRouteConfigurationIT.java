/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api.camel;

import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectDeployer;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;

/**
 * A route file with a top-level route configuration starts, and keeps running once another route
 * file is published (#9402).
 */
public class CamelRouteConfigurationIT extends IntegrationTest {

    private static final String PROJECT = "CamelRouteConfigurationIT";

    private static final String OTHER_PROJECT = "CamelRouteConfigurationITOther";

    @Autowired
    private ProjectDeployer projectDeployer;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void theConfiguredRouteRunsBeforeAndAfterAnotherFileIsPublished() {
        projectDeployer.deploy(PROJECT);
        assertAnswer("CamelRouteConfigurationITRoute", "Recovered by the shared policy");

        projectDeployer.deploy(OTHER_PROJECT);
        assertAnswer("CamelRouteConfigurationITOtherRoute", "Answered by the other route");
        assertAnswer("CamelRouteConfigurationITRoute", "Recovered by the shared policy");
    }

    private void assertAnswer(String path, String body) {
        restAssuredExecutor.execute( //
                () -> given().when()
                             .get("/services/integrations/" + path)
                             .then()
                             .statusCode(200)
                             .body(containsString(body)),
                25);
    }
}
