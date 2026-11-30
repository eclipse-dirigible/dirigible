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
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;

import org.eclipse.dirigible.components.data.sources.domain.DataSource;
import org.eclipse.dirigible.components.data.sources.service.DataSourceService;
import org.eclipse.dirigible.components.security.oauth.domain.ClientRegistration;
import org.eclipse.dirigible.components.security.oauth.service.DynamicClientRegistrationRepository;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.restassured.http.ContentType;

/**
 * A stored credential - a data source password, an OAuth client secret - is accepted on write and
 * never answered back on read, by any of the read endpoints the IDE uses. An update that omits it
 * keeps the stored one, since no reader can echo it back.
 */
class WriteOnlyCredentialsIT extends IntegrationTest {

    private static final String DATA_SOURCES = "/services/data/sources";
    private static final String CLIENT_REGISTRATIONS = "/services/security/client-registrations";
    private static final String DATA_SOURCE_NAME = "WriteOnlyCredentialsDS";
    private static final String DATA_SOURCE_PASSWORD = "ds-password-value";
    private static final String CLIENT_ID = "write-only-credentials-client";
    private static final String CLIENT_SECRET = "client-secret-value";

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private DataSourceService dataSourceService;

    @Autowired
    private DynamicClientRegistrationRepository clientRegistrationRepository;

    @Test
    void data_source_password_is_never_read_back_and_survives_an_update_without_it() {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(dataSourceBody("sa", "\"password\":\"" + DATA_SOURCE_PASSWORD + "\""))
                                                 .when()
                                                 .post(DATA_SOURCES)
                                                 .then()
                                                 .statusCode(201));
        Long id = dataSourceService.findByName(DATA_SOURCE_NAME)
                                   .getId();

        restAssuredExecutor.execute(() -> given().when()
                                                 .get(DATA_SOURCES)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.name == '" + DATA_SOURCE_NAME + "' }.username", equalTo("sa"))
                                                 .body("find { it.name == '" + DATA_SOURCE_NAME + "' }", not(hasKey("password"))));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(DATA_SOURCES + "/" + id)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", not(hasKey("password"))));
        restAssuredExecutor.execute(() -> given().queryParam("name", DATA_SOURCE_NAME)
                                                 .when()
                                                 .get(DATA_SOURCES + "/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", not(hasKey("password"))));
        restAssuredExecutor.execute(() -> given().queryParam("size", 1000)
                                                 .when()
                                                 .get(DATA_SOURCES + "/pages")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("content.find { it.name == '" + DATA_SOURCE_NAME + "' }", not(hasKey("password"))));

        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(dataSourceBody("sa2", null))
                                                 .when()
                                                 .put(DATA_SOURCES + "/" + id)
                                                 .then()
                                                 .statusCode(201));
        DataSource updated = dataSourceService.findById(id);
        assertThat(updated.getUsername()).isEqualTo("sa2");
        assertThat(updated.getPassword()).as("an update without a password keeps the stored one")
                                         .isEqualTo(DATA_SOURCE_PASSWORD);

        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(dataSourceBody("sa2", "\"password\":\"\""))
                                                 .when()
                                                 .put(DATA_SOURCES + "/" + id)
                                                 .then()
                                                 .statusCode(201));
        assertThat(dataSourceService.findById(id)
                                    .getPassword()).as("a password the caller sends replaces the stored one")
                                                   .isEmpty();
    }

    @Test
    void client_secret_is_never_read_back_and_survives_an_update_without_it() {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(clientRegistrationBody("\"clientSecret\":\"" + CLIENT_SECRET + "\""))
                                                 .when()
                                                 .post(CLIENT_REGISTRATIONS)
                                                 .then()
                                                 .statusCode(201));
        String id = clientRegistrationRepository.findByClientId(CLIENT_ID)
                                                .orElseThrow()
                                                .getId();

        restAssuredExecutor.execute(() -> given().when()
                                                 .get(CLIENT_REGISTRATIONS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.clientId == '" + CLIENT_ID + "' }.name", equalTo("write-only"))
                                                 .body("find { it.clientId == '" + CLIENT_ID + "' }", not(hasKey("clientSecret"))));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(CLIENT_REGISTRATIONS + "/" + id)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", not(hasKey("clientSecret"))));
        restAssuredExecutor.execute(() -> given().queryParam("clientId", CLIENT_ID)
                                                 .when()
                                                 .get(CLIENT_REGISTRATIONS + "/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", not(hasKey("clientSecret"))));

        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(clientRegistrationBody(null))
                                                 .when()
                                                 .put(CLIENT_REGISTRATIONS + "/" + id)
                                                 .then()
                                                 .statusCode(201));
        ClientRegistration updated = clientRegistrationRepository.findById(id)
                                                                 .orElseThrow();
        assertThat(updated.getClientSecret()).as("an update without a secret keeps the stored one")
                                             .isEqualTo(CLIENT_SECRET);
    }

    private static String dataSourceBody(String username, String passwordMember) {
        return "{\"name\":\"" + DATA_SOURCE_NAME + "\",\"driver\":\"org.h2.Driver\",\"url\":\"jdbc:h2:mem:writeonlycredentials\","
                + "\"username\":\"" + username + "\"" + (passwordMember == null ? "" : "," + passwordMember) + "}";
    }

    private static String clientRegistrationBody(String secretMember) {
        return "{\"name\":\"write-only\",\"clientId\":\"" + CLIENT_ID + "\"" + (secretMember == null ? "" : "," + secretMember)
                + ",\"redirectUri\":\"http://localhost/callback\",\"authorizationGrantType\":\"authorization_code\",\"scope\":\"openid\","
                + "\"tokenUri\":\"http://localhost/token\",\"authorizationUri\":\"http://localhost/authorize\","
                + "\"userInfoUri\":\"http://localhost/userinfo\",\"issuerUri\":\"http://localhost\",\"jwkSetUri\":\"http://localhost/jwks\","
                + "\"userNameAttributeName\":\"sub\"}";
    }
}
