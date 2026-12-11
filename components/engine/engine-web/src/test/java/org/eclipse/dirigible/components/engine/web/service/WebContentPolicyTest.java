/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.web.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebContentPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {"/app/gen/app/api/order/OrderController.java", "app/custom/OrderAction.java", "/app/app.intent",
            "/app/gen/app/lib/x.jar", "/app/Hello.class", "/app/service.ts", "/app/tasks/daily.job", "/app/events/created.listener",
            "/app/routes/import.camel", "/app/process.bpmn", "/app/app.roles", "/app/security.access", "/app/app.model", "/app/app.edm",
            "/app/app.model.gen", "/app/data.csvim", "/app/db.datasource", "/app/m/001.migration", "/app/doc.print",
            "/app/ext/menu.extension", "/app/Hello.JAVA", "/app/Hello.java.", "/app/Hello.java. .", "/app/Hello.java::$DATA",
            "/app/Hello.java ", "/app/pages/product.ssr.html", "/app/pages/fragments/card.SSR.HTML", "/app/pages/layout.ssr.html.",
            "/app/pages/home.ssr.html::$DATA"})
    void refusesServerSideFiles(String path) {
        assertTrue(WebContentPolicy.isServerSide(path), path);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/app/gen/app/index.html", "/app/gen/app/js/app.js", "/app/js/module.mjs", "/app/css/theme.css",
            "/app/gen/app/i18n/en.json", "/app/project.json", "/app/img/logo.svg", "/app/fonts/x.woff2", "/app/api/app.openapi",
            "/app/readme.md", "/app/", "/app/LICENSE", "/app/java/index.html", "/app.java/index.html", "/app/ssr.html",
            "/app/pages/ssr/index.html", "/app/product.ssr.htm"})
    void servesWebContent(String path) {
        assertFalse(WebContentPolicy.isServerSide(path), path);
    }
}
