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

import java.nio.charset.StandardCharsets;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.http.ContentType;

/**
 * Every refusal a person reads is translated by the server from the platform catalog, in one error
 * body (dirigible #8856): one method per module whose refusals moved to the catalog, each answering
 * a refusal in Bulgarian with its {@code messageKey} and, where it is about one input, its
 * {@code field}.
 */
// One boot for the whole class: the methods share the instance and leave nothing another trips on.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PlatformRefusalsI18nIT extends IntegrationTest {

    private static final String BG = "bg";

    private static final long TIMEOUT_SECONDS = 60;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    /**
     * A value a generated controller cannot bind is the person's input refused, about the parameter it
     * names - not the coercion's own text.
     */
    @Test
    void aControllerParameterThatDoesNotBindIsRefusedInBulgarian() {
        String project = "platform-refusals-it";
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + project + "/probe/ProbeController.java", """
                package probe;
                import org.eclipse.dirigible.sdk.http.Controller;
                import org.eclipse.dirigible.sdk.http.Get;
                import org.eclipse.dirigible.sdk.http.QueryParam;
                @Controller
                public class ProbeController {
                    @Get("/page")
                    public String page(@QueryParam("limit") Integer limit) {
                        return String.valueOf(limit);
                    }
                }
                """.getBytes(StandardCharsets.UTF_8), false, "text/x-java", true);
        synchronizationProcessor.forceProcessSynchronizers();
        restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                 .when()
                                                 .get("/services/java/" + project + "/probe/ProbeController/page?limit=abc")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("Въведената стойност не е валидна."))
                                                 .body("messageKey", equalTo("application-core:refusals.request.invalidValue"))
                                                 .body("field", equalTo("limit"))
                                                 .body("error", equalTo("Bad Request")),
                TIMEOUT_SECONDS);
    }

    /** A tenant setting without a key is refused about the key input, before anything is stored. */
    @Test
    void aTenantSettingWithoutAKeyIsRefusedInBulgarian() {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                 .contentType(ContentType.JSON)
                                                 .body("{\"key\": \" \", \"value\": \"x\"}")
                                                 .when()
                                                 .put("/services/core/configurations/tenant")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("Въведете ключа на настройката."))
                                                 .body("messageKey", equalTo("application-core:refusals.tenantConfig.keyRequired"))
                                                 .body("field", equalTo("key")),
                TIMEOUT_SECONDS);
    }

    /**
     * Asking the Settings page for a group of settings that does not exist is refused about the group.
     */
    @Test
    void anUnknownTenantSettingsGroupIsRefusedInBulgarian() {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                 .when()
                                                 .get("/services/core/configurations/tenant/descriptors?group=no-such-group")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("Няма група настройки с това име."))
                                                 .body("messageKey", equalTo("application-core:refusals.tenantConfig.unknownGroup"))
                                                 .body("field", equalTo("group")),
                TIMEOUT_SECONDS);
    }
}
