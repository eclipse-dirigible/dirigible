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
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectDeployer;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A public site under {@code TOKEN_GROUPS}: a visitor carries no token and no selection, so the
 * host is what names the tenant whose site is asked for - and with
 * {@code DIRIGIBLE_TENANT_PUBLIC_HOST_REQUIRED} a host that names no provisioned tenant is a 404,
 * never the default tenant's site.
 * <p>
 * The fixture's page and its public script both answer the id of the tenant they run in. The
 * strategy and the setting are set in a static {@code @BeforeAll}, because {@code TenantExtractor}
 * reads them when the context is refreshed, which happens after it.
 */
// One boot for the class: the tenant provisioning is expensive and the tests only read.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Tag("slow")
class PublicSiteTenantIT extends IntegrationTest {

    private static final String PROJECT = "public-site-tenant-it";

    private static final String SITE = "/public/pages/" + PROJECT + "/";

    /**
     * A public script answering the id of the tenant it runs in: an endpoint under {@code /public/}
     * that is not a site, which takes its tenant from the host as well (#9292). Opened to anonymous
     * callers by the fixture's {@code security/public-js.access}.
     */
    private static final String SCRIPT = "/public/js/" + PROJECT + "/js/tenant.mjs";

    /**
     * A route the fixture's {@code security/staff.access} reserves for a role the default tenant's user
     * holds.
     */
    private static final String RESERVED_PAGE = SITE + "staff";

    /** How long the access verifier may take to pick up the project's constraints. */
    private static final long ACCESS_SYNC_SECONDS = 60;

    private static final String DEFAULT_TENANT_ID = DirigibleTestTenant.createDefaultTenant()
                                                                       .getId();

    private static DirigibleTestTenant provisionedTenant;
    private static DirigibleTestTenant tenantAwaitingProvisioning;

    @Autowired
    private ProjectDeployer projectDeployer;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @BeforeAll
    static void useTokenGroupsWithARequiredPublicHost() {
        DirigibleConfig.MULTI_TENANT_MODE_ENABLED.setBooleanValue(true);
        DirigibleConfig.TENANT_RESOLUTION_STRATEGY.setStringValue("TOKEN_GROUPS");
        DirigibleConfig.APP_ID.setStringValue("shop");
        DirigibleConfig.TENANT_PUBLIC_HOST_REQUIRED.setBooleanValue(true);
    }

    @BeforeEach
    void provisionTenantsAndPublishTheSite() {
        if (provisionedTenant != null) {
            return;
        }
        DirigibleTestTenant created = new DirigibleTestTenant("public-site-tenant-it");
        createTenants(created);
        waitForTenantProvisioning(created);

        // Registered after the provisioning pass, so it stays in status INITIAL for this class.
        DirigibleTestTenant awaiting = new DirigibleTestTenant("public-site-unprovisioned-it");
        createTenants(awaiting);

        projectDeployer.deploy("PublicSiteTenantIT/" + PROJECT);
        provisionedTenant = created;
        tenantAwaitingProvisioning = awaiting;
    }

    @Test
    void anAnonymousRequestRunsInTheTenantItsHostNames() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SITE)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(containsString("<p id=\"tenant\">" + provisionedTenant.getId() + "</p>")),
                provisionedTenant.getHost());
    }

    @Test
    void theInstancesOwnHostServesTheDefaultTenantsSite() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SITE)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(containsString("<p id=\"tenant\">" + DEFAULT_TENANT_ID + "</p>")),
                "localhost");
    }

    @Test
    void aRouteReservedForARoleIsNoPageOfATenantsPublicSite() {
        // The route exists: the secured prefix serves it to a user with the role, so the 404s below are the
        // constraint's.
        DirigibleTestTenant defaultTenant = DirigibleTestTenant.createDefaultTenant();
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/pages/" + PROJECT + "/staff")
                                                 .then()
                                                 .statusCode(200)
                                                 .body(containsString("<p id=\"tenant\">" + DEFAULT_TENANT_ID + "</p>")),
                "localhost", defaultTenant.getUsername(), defaultTenant.getPassword());
        await().atMost(ACCESS_SYNC_SECONDS, TimeUnit.SECONDS)
               .untilAsserted(() -> restAssuredExecutor.execute(() -> given().when()
                                                                             .get(RESERVED_PAGE)
                                                                             .then()
                                                                             .statusCode(404),
                       provisionedTenant.getHost()));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(RESERVED_PAGE)
                                                 .then()
                                                 .statusCode(404),
                "localhost");
    }

    @Test
    void anUnknownHostIsNotFound() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SITE)
                                                 .then()
                                                 .statusCode(404),
                "unknown-public-site.localhost");
    }

    @Test
    void theHostOfATenantThatIsNotProvisionedIsNotFound() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SITE)
                                                 .then()
                                                 .statusCode(404),
                tenantAwaitingProvisioning.getHost());
    }

    @Test
    void aSignedInRequestIsNotMovedByTheHost() {
        DirigibleTestTenant defaultTenant = DirigibleTestTenant.createDefaultTenant();
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SITE)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(containsString("<p id=\"tenant\">" + DEFAULT_TENANT_ID + "</p>")),
                provisionedTenant.getHost(), defaultTenant.getUsername(), defaultTenant.getPassword());
    }

    @Test
    void anAnonymousPublicScriptRunsInTheTenantItsHostNames() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SCRIPT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(equalTo(provisionedTenant.getId())),
                provisionedTenant.getHost());
    }

    @Test
    void anAnonymousPublicScriptOnTheInstancesOwnHostRunsInTheDefaultTenant() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SCRIPT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(equalTo(DEFAULT_TENANT_ID)),
                "localhost");
    }

    @Test
    void anAnonymousPublicScriptOnAnUnknownHostIsNotFound() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(SCRIPT)
                                                 .then()
                                                 .statusCode(404),
                "unknown-public-site.localhost");
    }
}
