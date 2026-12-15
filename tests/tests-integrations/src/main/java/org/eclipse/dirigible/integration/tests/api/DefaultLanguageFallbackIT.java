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
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;

import java.nio.charset.StandardCharsets;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A text missing in the chosen language reads the installation's default language - the first of
 * {@code DIRIGIBLE_APPLICATION_LANGUAGES} - before the authored English text (#9373). On
 * {@code bg,en,ro} with a partial Romanian catalog, a Romanian user reads a refusal Romanian where
 * it is translated, Bulgarian where only Bulgarian has it, and English where neither has it; with
 * an English default nothing changes. The labels' side of the same chain is
 * {@code HarmoniaLocaleStoreIT}, over the shipped {@code i18n.js}.
 */
// One boot for the whole class: the methods share the probe project and read nothing another
// writes.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DefaultLanguageFallbackIT extends IntegrationTest {

    private static final String PROJECT = "default-language-fallback-it";

    private static final String PROBE = "/services/java/" + PROJECT + "/probe/ProbeController/";

    private static final long TIMEOUT_SECONDS = 60;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @BeforeEach
    void publishProbe() {
        write("probe/ProbeController.java", """
                package probe;
                import org.eclipse.dirigible.sdk.db.CheckMessages;
                import org.eclipse.dirigible.sdk.http.Controller;
                import org.eclipse.dirigible.sdk.http.Get;
                @Controller
                public class ProbeController {
                    @Get("/translated")
                    public String translated() {
                        throw CheckMessages.refusal("%1$s:checks.translated", "Translated everywhere.");
                    }
                    @Get("/bulgarian")
                    public String bulgarian() {
                        throw CheckMessages.refusal("%1$s:checks.bulgarian", "Translated in Bulgarian only.");
                    }
                    @Get("/untranslated")
                    public String untranslated() {
                        throw CheckMessages.refusal("%1$s:checks.untranslated", "Translated nowhere.");
                    }
                }
                """.formatted(PROJECT));
        write("i18n/bg-BG/checks.json", """
                {"checks": {"translated": "Преведено навсякъде.", "bulgarian": "Преведено само на български."}}
                """);
        write("i18n/ro/checks.json", """
                {"checks": {"translated": "Tradus peste tot."}}
                """);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    @AfterEach
    void restoreLanguages() {
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }

    @Test
    void aRomanianUserReadsAMissingRefusalInTheDefaultLanguage() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en,ro");

        assertRefusal("translated", "ro", "Tradus peste tot.");
        assertRefusal("bulgarian", "ro", "Преведено само на български.");
        assertRefusal("untranslated", "ro", "Translated nowhere.");
    }

    /** A platform refusal has no Romanian catalog at all: the whole of it reads Bulgarian. */
    @Test
    void aPlatformRefusalWithoutARomanianCatalogReadsTheDefaultLanguage() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en,ro");

        restAssuredExecutor.execute(() -> given().header("Accept-Language", "ro")
                                                 .when()
                                                 .get("/services/inbox/tasks?type=all")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message",
                                                         equalTo("Този списък показва само вашите задачи - изберете assignee или groups."))
                                                 .body("messageKey", equalTo("application-core:refusals.bpm.listingType")),
                TIMEOUT_SECONDS);
    }

    /**
     * An English reader whose catalog lacks a key reads the authored English, never the Bulgarian
     * default - the page renders English for it too.
     */
    @Test
    void anEnglishUserReadsTheAuthoredTextNotTheDefaultLanguage() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en,ro");

        assertRefusal("bulgarian", "en", "Translated in Bulgarian only.");
    }

    /** With an English default the authored text stands, as before. */
    @Test
    void anEnglishDefaultLanguageLeavesTheAuthoredText() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg,ro");

        assertRefusal("translated", "ro", "Tradus peste tot.");
        assertRefusal("bulgarian", "ro", "Translated in Bulgarian only.");
    }

    /** The catalogs {@code i18n.js} asks for: the chosen language's and the default language's. */
    @Test
    void theLocalesServiceAnswersTheChosenAndTheDefaultLanguage() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en,ro");

        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/platform/extensions/locales?extensionPoints=platform-locales"
                                                         + "&extensionPoints=application-locales&langs=ro&langs=bg&namespaces=" + PROJECT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("translations.ro.'" + PROJECT + "'.checks.translated", equalTo("Tradus peste tot."))
                                                 .body("translations.'bg-BG'.'" + PROJECT + "'.checks.bulgarian",
                                                         equalTo("Преведено само на български."))
                                                 .body("translations", not(hasKey("en-US"))),
                TIMEOUT_SECONDS);
    }

    private void assertRefusal(String probe, String language, String message) {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", language)
                                                 .when()
                                                 .get(PROBE + probe)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo(message))
                                                 .body("messageKey", equalTo(PROJECT + ":checks." + probe)),
                TIMEOUT_SECONDS);
    }

    private void write(String path, String content) {
        String location = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/" + path;
        if (repository.hasResource(location)) {
            return;
        }
        repository.createResource(location, content.getBytes(StandardCharsets.UTF_8), false,
                path.endsWith(".java") ? "text/x-java" : "application/json", true);
    }
}
