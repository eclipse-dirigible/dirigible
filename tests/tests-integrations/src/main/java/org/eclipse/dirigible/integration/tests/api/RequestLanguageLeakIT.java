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

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A language a request binds with {@code User.setLanguage} and never clears ends with the request
 * (#9043): the pooled Tomcat worker that served it must answer the next caller in that caller's
 * {@code Accept-Language}, not in the leaked one.
 */
class RequestLanguageLeakIT extends IntegrationTest {

    private static final String PROJECT = "request-language-leak-it";

    private static final String ENDPOINT = "/services/java/" + PROJECT + "/demo/Language";

    private static final String LEAKED = "zz-QA-HUNT";

    private static final int ROUNDS = 100;

    private static final int READS_PER_ROUND = 2;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_language_a_request_leaves_bound_does_not_answer_the_next_callers() {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/demo/Language.java",
                HANDLER.getBytes(StandardCharsets.UTF_8), false, "text/x-java", true);
        synchronizationProcessor.forceProcessSynchronizers();
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg")
                                                 .when()
                                                 .get(ENDPOINT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(equalTo("bg")),
                30);

        Map<String, Integer> answers = restAssuredExecutor.executeWithResult(() -> {
            Map<String, Integer> seen = new TreeMap<>();
            for (int i = 0; i < ROUNDS; i++) {
                given().queryParam("bind", LEAKED)
                       .when()
                       .get(ENDPOINT)
                       .then()
                       .statusCode(200);
                // Two reads per bind: Tomcat hands its workers out in turn, and with one read per bind
                // the reads would never land on a worker a bind used.
                for (int read = 0; read < READS_PER_ROUND; read++) {
                    String language = given().header("Accept-Language", "bg")
                                             .when()
                                             .get(ENDPOINT)
                                             .then()
                                             .statusCode(200)
                                             .extract()
                                             .asString();
                    seen.merge(language, 1, Integer::sum);
                }
            }
            return seen;
        });

        assertThat(answers).containsExactly(Map.entry("bg", ROUNDS * READS_PER_ROUND));
    }

    /**
     * Binds the {@code bind} parameter's language and never clears it; otherwise answers the language.
     */
    private static final String HANDLER = """
            package demo;
            import jakarta.servlet.http.HttpServletRequest;
            import jakarta.servlet.http.HttpServletResponse;
            import org.eclipse.dirigible.engine.java.handler.JavaHandler;
            import org.eclipse.dirigible.sdk.security.User;
            public class Language implements JavaHandler {
                @Override
                public void handle(HttpServletRequest request, HttpServletResponse response) throws Exception {
                    response.setContentType("text/plain");
                    String bind = request.getParameter("bind");
                    if (bind != null) {
                        User.setLanguage(bind);
                        response.getWriter().write("bound");
                    } else {
                        response.getWriter().write(User.getLanguage());
                    }
                }
            }
            """;
}
