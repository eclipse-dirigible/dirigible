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

import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.http.ContentType;

/**
 * The user, tenant, client-registration and data source administration endpoints refuse a body they
 * cannot store with a 400 naming the field, a taken name with a 409, and an unknown id with a 404 -
 * never with a 500 carrying a persistence-layer message.
 */
// One Dirigible boot for the whole class: every method works on its own names.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AdminInputValidationIT extends IntegrationTest {

    private static final String USERS = "/services/security/users";
    private static final String TENANTS = "/services/security/tenants";
    private static final String CLIENT_REGISTRATIONS = "/services/security/client-registrations";
    private static final String DATA_SOURCES = "/services/data/sources";
    private static final String DEFAULT_TENANT = "default-tenant";

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void users() {
        post(USERS, "{}", 400, "Missing required field(s): username, password, tenant");
        post(USERS, "{\"username\":\"aiv-nopass\",\"tenant\":\"" + DEFAULT_TENANT + "\",\"roles\":[]}", 400,
                "Missing required field(s): password");
        post(USERS, "{\"username\":\"aiv-notenant\",\"password\":\"pw\",\"tenant\":\"aiv-no-such-tenant\",\"roles\":[]}", 400,
                "There is no tenant [aiv-no-such-tenant]");

        post(USERS, "{\"username\":\"aiv-badrole\",\"password\":\"pw\",\"tenant\":\"" + DEFAULT_TENANT + "\",\"roles\":[999999]}", 400,
                "There is no role with id [999999]");
        restAssuredExecutor.execute(() -> given().queryParam("username", "aiv-badrole")
                                                 .queryParam("tenant", DEFAULT_TENANT)
                                                 .when()
                                                 .get(USERS + "/search")
                                                 .then()
                                                 .statusCode(404));

        String user = "{\"username\":\"aiv-dup\",\"password\":\"pw\",\"tenant\":\"" + DEFAULT_TENANT + "\",\"roles\":[]}";
        created(USERS, user);
        post(USERS, user, 409, "User [aiv-dup] already exists in tenant [" + DEFAULT_TENANT + "]");

        put(USERS + "/aiv-no-such-user", user, 404, "There is no user with id [aiv-no-such-user]");
        get(USERS + "/aiv-no-such-user", 404);
    }

    @Test
    void tenants() {
        post(TENANTS, "{}", 400, "Missing required field(s): name, subdomain");
        post(TENANTS, "{\"name\":\"aiv-bad\",\"subdomain\":\"AIV bad!\"}", 400, "Invalid subdomain [AIV bad!]");

        String tenant = "{\"name\":\"aiv-tenant\",\"subdomain\":\"aiv-tenant\"}";
        created(TENANTS, tenant);
        post(TENANTS, "{\"name\":\"aiv-tenant-2\",\"subdomain\":\"aiv-tenant\"}", 409, "Subdomain [aiv-tenant] is already used by tenant");

        restAssuredExecutor.execute(() -> given().queryParam("subdomain", "aiv-nope")
                                                 .when()
                                                 .get(TENANTS + "/search")
                                                 .then()
                                                 .statusCode(404)
                                                 .body("message", equalTo("There is no tenant with subdomain [aiv-nope]")));
        get(TENANTS + "/aiv-no-such-tenant", 404);
        put(TENANTS + "/aiv-no-such-tenant", tenant, 404, "There is no tenant with id [aiv-no-such-tenant]");
    }

    @Test
    void clientRegistrations() {
        post(CLIENT_REGISTRATIONS, "{}", 400,
                "Missing required field(s): name, clientId, clientSecret, redirectUri, authorizationGrantType, scope, tokenUri,"
                        + " authorizationUri, userInfoUri, issuerUri, jwkSetUri, userNameAttributeName");

        String registration = "{\"name\":\"aiv-client\",\"clientId\":\"aiv-client-id\",\"clientSecret\":\"s\","
                + "\"redirectUri\":\"http://localhost/callback\",\"authorizationGrantType\":\"authorization_code\",\"scope\":\"openid\","
                + "\"tokenUri\":\"http://localhost/token\",\"authorizationUri\":\"http://localhost/authorize\","
                + "\"userInfoUri\":\"http://localhost/userinfo\",\"issuerUri\":\"http://localhost\",\"jwkSetUri\":\"http://localhost/jwks\","
                + "\"userNameAttributeName\":\"sub\"}";
        created(CLIENT_REGISTRATIONS, registration);
        post(CLIENT_REGISTRATIONS, registration, 409, "A client registration named [aiv-client] already exists");

        restAssuredExecutor.execute(() -> given().queryParam("clientId", "aiv-nope")
                                                 .when()
                                                 .get(CLIENT_REGISTRATIONS + "/search")
                                                 .then()
                                                 .statusCode(404));
        get(CLIENT_REGISTRATIONS + "/aiv-no-such-registration", 404);
    }

    @Test
    void dataSources() {
        post(DATA_SOURCES, "{}", 400, "Missing required field(s): name, driver, url");

        String dataSource =
                "{\"name\":\"AIV_DS\",\"driver\":\"org.h2.Driver\",\"url\":\"jdbc:h2:mem:aiv\",\"username\":\"sa\",\"password\":\"\"}";
        created(DATA_SOURCES, dataSource);
        post(DATA_SOURCES, dataSource, 409, "A data source named [AIV_DS] already exists");

        put(DATA_SOURCES + "/999999999", "{}", 404, "There is no data source with id [999999999]");
        get(DATA_SOURCES + "/999999999", 404);
        restAssuredExecutor.execute(() -> given().queryParam("name", "AIV_NOPE")
                                                 .when()
                                                 .get(DATA_SOURCES + "/search")
                                                 .then()
                                                 .statusCode(404));
    }

    private void created(String path, String body) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .post(path)
                                                 .then()
                                                 .statusCode(201));
    }

    private void post(String path, String body, int status, String message) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .post(path)
                                                 .then()
                                                 .statusCode(status)
                                                 .body("message", containsString(message))
                                                 .body("message", not(containsString("SQL"))));
    }

    private void put(String path, String body, int status, String message) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .put(path)
                                                 .then()
                                                 .statusCode(status)
                                                 .body("message", containsString(message)));
    }

    private void get(String path, int status) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(path)
                                                 .then()
                                                 .statusCode(status));
    }
}
