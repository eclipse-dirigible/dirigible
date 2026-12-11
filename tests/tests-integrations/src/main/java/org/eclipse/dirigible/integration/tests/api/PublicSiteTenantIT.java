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
 * The fixture's page renders the id of the tenant it runs in. The strategy and the setting are set
 * in a static {@code @BeforeAll}, because {@code TenantExtractor} reads them when the context is
 * refreshed, which happens after it.
 */
// One boot for the class: the tenant provisioning is expensive and the tests only read.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Tag("slow")
class PublicSiteTenantIT extends IntegrationTest {

    private static final String PROJECT = "public-site-tenant-it";

    private static final String SITE = "/public/pages/" + PROJECT + "/";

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
}
