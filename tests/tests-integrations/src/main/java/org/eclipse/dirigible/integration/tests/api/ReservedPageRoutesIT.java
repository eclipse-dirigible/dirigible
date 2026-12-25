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
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectDeployer;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.response.Response;

/**
 * A route of a site that the project's {@code .access} constraint reserves for a role is a page of
 * {@code /services/pages} only: under {@code /public/pages} it is answered as a page the site does
 * not have, to a visitor and to a signed-in user alike, while the routes without a constraint, or
 * with the role {@code Public}, stay public.
 */
// One boot for the class: the tests only read the one project published in setUp.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReservedPageRoutesIT extends IntegrationTest {

    private static final String PROJECT = "reserved-pages-it";

    private static final String SECURED_SITE = "/services/pages/" + PROJECT;

    private static final String PUBLIC_SITE = "/public/pages/" + PROJECT;

    private static final String LOCALHOST = "localhost";

    /** How long the access verifier may take to pick up the project's constraints. */
    private static final long ACCESS_SYNC_SECONDS = 60;

    @Autowired
    private ProjectDeployer projectDeployer;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    private static boolean deployed;

    /**
     * Publishes the site once and waits until its constraints are in force: the access verifier reads
     * them on its own schedule, and every constraint of the project arrives in the same reading.
     */
    @BeforeEach
    void setUp() {
        if (!deployed) {
            projectDeployer.deploy("ReservedPageRoutesIT/" + PROJECT);
            deployed = true;
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SECURED_SITE + "/audit")
                                                 .then()
                                                 .statusCode(403),
                ACCESS_SYNC_SECONDS);
    }

    @Test
    void aVisitorIsAnsweredTheSitesOwnNotFoundPageForAReservedRoute() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SITE + "/team")
                                                 .then()
                                                 .statusCode(404)
                                                 .header("X-Robots-Tag", "noindex")
                                                 .body(equalTo("<p id=\"missing\">no such page: /team</p>\n")),
                LOCALHOST);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SITE + "/audit")
                                                 .then()
                                                 .statusCode(404)
                                                 .body(equalTo("<p id=\"missing\">no such page: /audit</p>\n")),
                LOCALHOST);
    }

    @Test
    void aReservedRouteAnswersAsARouteTheSiteDoesNotHave() {
        restAssuredExecutor.execute(() -> {
            Response reserved = given().when()
                                       .get(PUBLIC_SITE + "/team");
            Response missing = given().when()
                                      .get(PUBLIC_SITE + "/no-such-route");

            assertEquals(404, missing.statusCode());
            assertEquals("<p id=\"missing\">no such page: /no-such-route</p>\n", missing.asString());
            assertEquals(missing.statusCode(), reserved.statusCode());
            assertEquals("<p id=\"missing\">no such page: /team</p>\n", reserved.asString());
            for (String header : List.of("Content-Type", "Content-Language", "Cache-Control", "X-Robots-Tag", "ETag")) {
                assertEquals(missing.header(header), reserved.header(header), header);
            }
        }, LOCALHOST);
    }

    @Test
    void theHeadersOfAReservedRouteAreNotServedEither() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .head(PUBLIC_SITE + "/team")
                                                 .then()
                                                 .statusCode(404),
                LOCALHOST);
    }

    @Test
    void aRouteUnderAReservedPathIsReservedWhateverItsVariableAndHoweverItIsWritten() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SITE + "/team/o'neil")
                                                 .then()
                                                 .statusCode(404),
                LOCALHOST);
        restAssuredExecutor.execute(() -> given().urlEncodingEnabled(false)
                                                 .when()
                                                 .get(PUBLIC_SITE + "/%74eam")
                                                 .then()
                                                 .statusCode(404),
                LOCALHOST);
    }

    @Test
    void aSignedInUserWithTheRoleIsNotServedItUnderThePublicPrefixEither() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SITE + "/team")
                                                 .then()
                                                 .statusCode(404)
                                                 .body(not(containsString("team area"))));
    }

    @Test
    void theSecuredPrefixStillServesItToAUserWithTheRoleAndRefusesOneWithout() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SECURED_SITE + "/team")
                                                 .then()
                                                 .statusCode(200)
                                                 .body(containsString("<p id=\"team\">team area</p>")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SECURED_SITE + "/audit")
                                                 .then()
                                                 .statusCode(403));
    }

    @Test
    void aRouteWithoutAConstraintOrWithThePublicRoleStaysPublic() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SITE + "/")
                                                 .then()
                                                 .statusCode(200)
                                                 .body(containsString("<p id=\"home\">home</p>")),
                LOCALHOST);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SITE + "/welcome")
                                                 .then()
                                                 .statusCode(200)
                                                 .body(containsString("<p id=\"welcome\">welcome</p>")),
                LOCALHOST);
    }

    @Test
    void theSitemapListsOnlyThePagesThePublicSiteServes() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SITE + "/sitemap.xml")
                                                 .then()
                                                 .statusCode(200)
                                                 .body(containsString(PUBLIC_SITE + "/welcome</loc>"))
                                                 .body(not(containsString(PUBLIC_SITE + "/team</loc>")))
                                                 .body(not(containsString(PUBLIC_SITE + "/audit</loc>"))),
                LOCALHOST);
    }
}
