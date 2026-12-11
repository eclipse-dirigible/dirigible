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
import static org.hamcrest.Matchers.startsWith;

import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectDeployer;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The same server-rendered pages, served to a signed-in user under {@code /services/pages}: the
 * security chain requires the sign-in, the project's {@code .access} constraint a role, and the
 * answer is never indexed nor kept by a shared cache. The handler reads the user through the SDK.
 */
// One boot for the class: the tests only read the one project published in setUp.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SecuredPagesIT extends IntegrationTest {

    private static final String PROJECT = "secured-pages-it";

    private static final String SECURED_SITE = "/services/pages/" + PROJECT;

    private static final String PUBLIC_SITE = "/public/pages/" + PROJECT;

    /** How long the access verifier may take to pick up the project's constraint. */
    private static final long ACCESS_SYNC_SECONDS = 60;

    @Autowired
    private ProjectDeployer projectDeployer;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    private static boolean deployed;

    @BeforeEach
    void setUp() {
        if (!deployed) {
            projectDeployer.deploy("SecuredPagesIT/" + PROJECT);
            deployed = true;
        }
    }

    @Test
    void aSignedInUserGetsThePageRenderedForThemWithSecuredLinks() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SECURED_SITE + "/account")
                                                 .then()
                                                 .statusCode(200)
                                                 .contentType(startsWith("text/html"))
                                                 .header("Cache-Control", "private, max-age=60")
                                                 .header("X-Robots-Tag", "noindex")
                                                 .body(containsString("<p id=\"user\">admin</p>"))
                                                 .body(containsString("href=\"" + SECURED_SITE + "/orders\""))
                                                 .body(containsString("href=\"/services/web/" + PROJECT + "/assets/site.css\"")));
    }

    @Test
    void anAnonymousRequestIsRefusedBeforeThePageRuns() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SECURED_SITE + "/account")
                                                 .then()
                                                 .statusCode(401),
                "localhost");
    }

    @Test
    void theSameSiteIsStillServedToAnyoneUnderThePublicPrefix() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SITE + "/account")
                                                 .then()
                                                 .statusCode(200)
                                                 .header("Cache-Control", "public, max-age=60")
                                                 .body(containsString("href=\"" + PUBLIC_SITE + "/orders\"")),
                "localhost");
    }

    @Test
    void aSecuredSiteHasNoSitemap() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SECURED_SITE + "/sitemap.xml")
                                                 .then()
                                                 .statusCode(404));
    }

    @Test
    void anAccessConstraintRefusesAUserWithoutItsRole() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SECURED_SITE + "/admin")
                                                 .then()
                                                 .statusCode(403),
                ACCESS_SYNC_SECONDS);
    }
}
