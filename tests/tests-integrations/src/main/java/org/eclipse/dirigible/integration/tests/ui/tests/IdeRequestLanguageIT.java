/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.junit.jupiter.api.Test;

import com.codeborne.selenide.Selenide;

/**
 * The IDE is English only (#8793), so it asks the platform for English on every request: a refusal
 * from the platform catalog reached it in the browser's language (#9121).
 *
 * <p>
 * Chrome runs in English here, so the page plays a Bulgarian browser: every XHR the page sent
 * without an {@code Accept-Language} of its own gets {@code bg}, as the browser adds its language
 * only when the page set none. A bare request shows the play works - it answers in Bulgarian - and
 * the IDE's two transports, {@code $http} (through {@code baseHttpInterceptor}) and the Import
 * view's uploader (the Database perspective's CSV and SQL import), ask for English over it.
 */
class IdeRequestLanguageIT extends UserInterfaceIntegrationTest {

    private static final String IMPORT_VIEW = "/services/web/view-import/import.html";
    private static final String SQL_IMPORT = "/services/data/sql/DefaultDB/PUBLIC";

    /**
     * The view's controller scope: the views run without AngularJS debug info, so no element.scope().
     */
    private static final String IMPORT_VIEW_SCOPE = """
            var injector = function () {
                var el = document.querySelector('[ng-app]');
                return el && window.angular && angular.element(el).injector();
            };
            var importScope = function () {
                var scope = injector() && injector().get('$rootScope').$$childHead;
                while (scope && !scope.uploader) scope = scope.$$nextSibling;
                return scope;
            };
            """;

    private static final String VIEW_READY = IMPORT_VIEW_SCOPE + "return !!importScope();";

    private static final String REQUESTS = IMPORT_VIEW_SCOPE + """
            var url = arguments[0];
            var done = arguments[arguments.length - 1];
            var proto = XMLHttpRequest.prototype;
            var open = proto.open, setHeader = proto.setRequestHeader, send = proto.send;
            var sent = [];
            proto.open = function () {
                this.headersSet = {};
                return open.apply(this, arguments);
            };
            proto.setRequestHeader = function (name, value) {
                this.headersSet[name.toLowerCase()] = value;
                return setHeader.call(this, name, value);
            };
            proto.send = function () {
                if (!('accept-language' in this.headersSet)) setHeader.call(this, 'Accept-Language', 'bg');
                sent.push(this.headersSet['accept-language'] || 'bg');
                return send.apply(this, arguments);
            };
            var script = function () {
                var form = new FormData();
                form.append('file', new Blob(['THIS IS NOT SQL'], { type: 'text/plain' }), 'refused.sql');
                return form;
            };
            var messageOf = function (text) {
                try { return JSON.parse(text).message; } catch (e) { return text; }
            };
            var result = {};

            var bare = new XMLHttpRequest();
            bare.open('POST', url);
            bare.onloadend = function () {
                result.bareStatus = bare.status;
                result.bareMessage = messageOf(bare.responseText);
                injector().get('$http')
                    .post(url, script(), { transformRequest: angular.identity, headers: { 'Content-Type': undefined } })
                    .catch(function (response) {
                        result.httpStatus = response.status;
                        result.httpMessage = response.data && response.data.message;
                    })
                    .finally(function () {
                        var scope = importScope();
                        scope.inDialog = true;
                        scope.importType = 'sql';
                        scope.uploadPath = url;
                        scope.uploader.onCompleteItem = function () {
                            result.uploaderLanguage = sent[sent.length - 1];
                            done(result);
                        };
                        scope.uploader.addToQueue([new File(['THIS IS NOT SQL'], 'refused.sql', { type: 'text/plain' })]);
                        scope.uploader.queue[scope.uploader.queue.length - 1].upload();
                    });
            };
            bare.send(script());
            """;

    @Test
    void the_ide_asks_for_english_whatever_the_browsers_language() {
        ide.openPath(IMPORT_VIEW);
        await().pollInSameThread()
               .atMost(30, TimeUnit.SECONDS)
               .until(() -> Boolean.TRUE.equals(Selenide.executeJavaScript(VIEW_READY)));

        Map<String, Object> result = Selenide.executeAsyncJavaScript(REQUESTS, SQL_IMPORT);

        assertEquals(400L, result.get("bareStatus"), "a refused script is a 400: " + result);
        assertTrue(String.valueOf(result.get("bareMessage"))
                         .startsWith("SQL скриптът не беше изпълнен"),
                "a request without a language of its own answers in the browser's: " + result);
        assertEquals(400L, result.get("httpStatus"), "a refused script is a 400: " + result);
        assertTrue(String.valueOf(result.get("httpMessage"))
                         .startsWith("The SQL script failed"),
                "an $http request of the IDE answers in English: " + result);
        assertEquals("en-US", result.get("uploaderLanguage"), "the Import view's uploader asks for English: " + result);
    }
}
