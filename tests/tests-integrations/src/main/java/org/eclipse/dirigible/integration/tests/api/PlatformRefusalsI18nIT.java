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
import static org.hamcrest.Matchers.containsStringIgnoringCase;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.startsWith;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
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

    /**
     * A browser preferring a language the installation does not offer, and Bulgarian after it, is
     * answered in Bulgarian (#9376): its first range alone would have been German, which no catalog
     * has, and the refusal read in its authored English.
     */
    @Test
    void aRefusalIsAnsweredInTheFirstOfferedLanguageTheBrowserAsksFor() {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "de-DE,de;q=0.9,bg;q=0.8")
                                                 .contentType(ContentType.JSON)
                                                 .body("{\"parentFolder\": \"/\", \"name\": \"a/b\"}")
                                                 .when()
                                                 .post("/services/documents/folder")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("Името не може да съдържа / или \\."))
                                                 .body("messageKey", equalTo("application-core:refusals.cms.nameHasSeparator")),
                TIMEOUT_SECONDS);
    }

    /** A folder name with a separator is refused before anything is written - about the name input. */
    @Test
    void aDocumentsFolderNameWithASeparatorIsRefusedInBulgarian() {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                 .contentType(ContentType.JSON)
                                                 .body("{\"parentFolder\": \"/\", \"name\": \"a/b\"}")
                                                 .when()
                                                 .post("/services/documents/folder")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("Името не може да съдържа / или \\."))
                                                 .body("messageKey", equalTo("application-core:refusals.cms.nameHasSeparator"))
                                                 .body("field", equalTo("name")),
                TIMEOUT_SECONDS);
    }

    /** A second folder of the same name is a 409; the folder is removed again, so no state is left. */
    @Test
    void aDocumentsFolderNameAlreadyTakenIsRefusedInBulgarian() {
        String name = "refusal-" + UUID.randomUUID();
        String body = "{\"parentFolder\": \"/\", \"name\": \"" + name + "\"}";
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .post("/services/documents/folder")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
        try {
            restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                     .contentType(ContentType.JSON)
                                                     .body(body)
                                                     .when()
                                                     .post("/services/documents/folder")
                                                     .then()
                                                     .statusCode(409)
                                                     .body("message", equalTo("В тази папка вече има елемент с име " + name + "."))
                                                     .body("messageKey", equalTo("application-core:refusals.cms.nameTaken"))
                                                     .body("messageParams.name", equalTo(name))
                                                     .body("field", equalTo("name")),
                    TIMEOUT_SECONDS);
        } finally {
            restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                     .body(List.of("/" + name))
                                                     .when()
                                                     .delete("/services/documents")
                                                     .then()
                                                     .statusCode(204),
                    TIMEOUT_SECONDS);
        }
    }

    /**
     * The Inbox lists the caller's own tasks only; asking it for every task is refused about the type.
     */
    @Test
    void anInboxListingOfEveryTaskIsRefusedInBulgarian() {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                 .when()
                                                 .get("/services/inbox/tasks?type=all")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message",
                                                         equalTo("Този списък показва само вашите задачи - изберете assignee или groups."))
                                                 .body("messageKey", equalTo("application-core:refusals.bpm.listingType"))
                                                 .body("field", equalTo("type")),
                TIMEOUT_SECONDS);
    }

    /** Retrying a process instance with no failed step is a 409 the Processes page shows. */
    @Test
    void aRetryOfAProcessInstanceWithNoFailedStepIsRefusedInBulgarian() {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                 .contentType(ContentType.JSON)
                                                 .body("{\"action\": \"RETRY\"}")
                                                 .when()
                                                 .post("/services/bpm/bpm-processes/instance/platform-refusals-it-no-such-instance")
                                                 .then()
                                                 .statusCode(409)
                                                 .body("message", equalTo("Тази инстанция на процес няма неуспешна стъпка за повторение."))
                                                 .body("messageKey", equalTo("application-core:refusals.bpm.nothingToRetry")),
                TIMEOUT_SECONDS);
    }

    /**
     * An issue decision that names no decision is refused about the decision, before the issue is read.
     */
    @Test
    void anIssueDecisionWithoutADecisionIsRefusedInBulgarian() {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                 .contentType(ContentType.JSON)
                                                 .body("{\"message\": \"x\"}")
                                                 .when()
                                                 .post("/services/issues/operator/1/decision")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo(
                                                         "Изберете решение: потвърждаване, отхвърляне, решаване или въпрос към докладвалия."))
                                                 .body("messageKey", equalTo("application-core:refusals.issues.decisionRequired"))
                                                 .body("field", equalTo("decision")),
                TIMEOUT_SECONDS);
    }

    /** Setting a number series' next value without naming the series is refused about the series. */
    @Test
    void aNumberSeriesCounterWithoutASeriesIsRefusedInBulgarian() {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                 .contentType(ContentType.JSON)
                                                 .body("{\"series\": \" \", \"next\": 1}")
                                                 .when()
                                                 .put("/services/core/numbering")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("Изберете серия за номериране."))
                                                 .body("messageKey", equalTo("application-core:refusals.numbering.seriesRequired"))
                                                 .body("field", equalTo("series")),
                TIMEOUT_SECONDS);
    }

    /**
     * A statement the database refuses in the Database shell's SQL console is the person's input
     * refused, with the driver's own message as the reason - which stays untranslated.
     */
    @Test
    void aStatementTheDatabaseRefusesIsRefusedInBulgarian() {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", BG)
                                                 .contentType(MediaType.TEXT_PLAIN_VALUE)
                                                 .accept(MediaType.APPLICATION_JSON_VALUE)
                                                 .body("SELECT * FROM PLATFORM_REFUSALS_IT_NO_SUCH_TABLE")
                                                 .when()
                                                 .post("/services/data/DefaultDB/query")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", startsWith("Заявката не беше изпълнена: "))
                                                 .body("messageKey", equalTo("application-core:refusals.dataManagement.statementFailed"))
                                                 .body("messageParams.reason",
                                                         containsStringIgnoringCase("PLATFORM_REFUSALS_IT_NO_SUCH_TABLE"))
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
