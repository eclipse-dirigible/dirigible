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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;

/**
 * The Database shell is a staff shell: a failure there shows the shell's own line with the
 * failure's message beside it, which the server sends to its paths only (#9124). A failure that
 * carries no message - or a proxy's page - shows the line alone, and a refused statement keeps its
 * sentence whole (#9059).
 *
 * <p>
 * The shell's access layer ({@code dbops.js}) and the shared fetch client ({@code api.js},
 * {@code apiError.js}) are evaluated in a polyglot context over a stubbed {@code fetch}, through
 * both the console's own POST and the shared client's GET.
 */
class DatabaseShellFailureMessageIT {

    private static final String LINE = "The statement could not be run.";

    private static final String FAILURE = "{\"status\":500,\"error\":\"Internal Server Error\","
            + "\"message\":\"missing artefact with name: [Gone]\",\"requestId\":\"r-1\"}";

    private static final String TEXTLESS = "{\"status\":500,\"error\":\"Internal Server Error\",\"requestId\":\"r-2\"}";

    @Test
    void a_failure_of_a_statement_shows_the_line_and_its_message() {
        assertEquals(LINE + " Reason: missing artefact with name: [Gone]", statementFailure(500, FAILURE));
    }

    @Test
    void a_failure_without_a_message_shows_the_line_alone() {
        assertEquals(LINE, statementFailure(500, TEXTLESS));
    }

    @Test
    void a_proxys_page_shows_the_line_alone() {
        assertEquals(LINE, statementFailure(502, "<html><body>Bad Gateway</body></html>"));
    }

    @Test
    void a_refused_statement_keeps_its_sentence_whole() {
        assertEquals("The statement failed: Table \"X\" not found; SQL statement: SELECT * FROM X WHERE 1 < 2",
                statementFailure(400,
                        "{\"status\":400,\"error\":\"Bad Request\",\"message\":"
                                + "\"The statement failed: Table \\\"X\\\" not found; SQL statement: SELECT * FROM X WHERE 1 < 2\","
                                + "\"messageKey\":\"application-core:refusals.dataManagement.statementFailed\"}"));
    }

    /** The explorer reads through the shared client, which keeps the body's message the same way. */
    @Test
    void a_failure_read_through_the_shared_client_shows_its_message_too() {
        try (Context context = load(500, FAILURE)) {
            context.eval("js", """
                    DatabaseOps.datasourceMetadata('Gone').then(
                      () => { __result = 'no failure'; },
                      (e) => { __result = DatabaseOps.failureMessage(e, 'The data source could not be read.'); });
                    """);
            assertEquals("The data source could not be read. Reason: missing artefact with name: [Gone]", context.eval("js", "__result")
                                                                                                                 .asString());
        }
    }

    /** What the console shows when its statement's request answers with this status and body. */
    private static String statementFailure(int status, String body) {
        try (Context context = load(status, body)) {
            context.eval("js", """
                    DatabaseOps.execute('Gone', 'SELECT 1').then(
                      () => { __result = 'no failure'; },
                      (e) => { __result = DatabaseOps.failureMessage(e, 'The statement could not be run.'); });
                    """);
            return context.eval("js", "__result")
                          .asString();
        }
    }

    private static Context load(int status, String body) {
        Context context = Context.newBuilder("js")
                                 .allowAllAccess(true)
                                 // See HarmoniaDateFormatIT: the interpreter-only notice corrupts the forked JVM's channel.
                                 .option("engine.WarnInterpreterOnly", "false")
                                 .build();
        context.getBindings("js")
               .putMember("__status", status);
        context.getBindings("js")
               .putMember("__body", body);
        context.eval("js", """
                var window = this;
                var __result = 'pending';
                var App = { services: {}, config: {} };
                var document = { addEventListener: function () {} };
                var console = { error: function () {}, warn: function () {}, log: function () {} };
                // T() in the default language: the baked fallback, interpolated.
                var T = function (key, fallback, options) {
                  return String(fallback).replace(/\\{\\{\\s*(\\w+)\\s*\\}\\}/g, function (match, name) {
                    return options && options[name] !== undefined ? options[name] : match;
                  });
                };
                // Every request answers with the status and body the test gives.
                var fetch = function () {
                  return Promise.resolve({
                    ok: __status < 400, status: __status, statusText: '',
                    headers: { get: function () { return null; } },
                    text: function () { return Promise.resolve(__body); },
                    json: function () { return Promise.resolve(JSON.parse(__body)); }
                  });
                };
                """);
        context.eval("js", read("/META-INF/dirigible/application-core/shell/js/services/api.js"));
        context.eval("js", read("/META-INF/dirigible/application-core/shell/js/services/apiError.js"));
        context.eval("js", read("/META-INF/dirigible/database/js/services/dbops.js"));
        return context;
    }

    private static String read(String resource) {
        try (InputStream in = DatabaseShellFailureMessageIT.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read " + resource, ex);
        }
    }
}
