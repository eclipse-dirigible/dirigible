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
 * The Monitoring shell is a staff shell: a failed job trigger, process action or issue action shows
 * the page's own line with the failure's message beside it, which the server sends to its paths
 * only (#9125). A failure that carries no message - or a proxy's page - shows the line alone, and a
 * refusal keeps its sentence whole (#8856).
 *
 * <p>
 * The shell's stores ({@code jobs.js}, {@code processes.js}, {@code issuesDesk.js}), its access
 * layer ({@code ops.js}) and the shared fetch client ({@code api.js}, {@code apiError.js}) are
 * evaluated in a polyglot context over a stubbed {@code fetch}.
 */
class MonitoringShellFailureMessageIT {

    private static final String LINE = "The action failed.";

    private static final String FAILURE =
            "{\"status\":500,\"error\":\"Internal Server Error\",\"message\":\"the ledger is locked\",\"requestId\":\"r-1\"}";

    private static final String TEXTLESS = "{\"status\":500,\"error\":\"Internal Server Error\",\"requestId\":\"r-2\"}";

    private static final String TRIGGER = "var s = Alpine.store('jobs'); s.triggerJobName = 'failing'; s.trigger()";

    private static final String RETRY = "var s = Alpine.store('processes'); s.selectedId = 'p-1'; s.act('RETRY')";

    private static final String DECIDE = "var s = Alpine.store('issuesDesk'); s.selected = { issue: { id: 7 } }; s.decide('CONFIRM')";

    @Test
    void a_failed_job_trigger_shows_the_line_and_its_message() {
        assertEquals(LINE + " Reason: the ledger is locked", actionResult("jobs", TRIGGER, 500, FAILURE));
    }

    @Test
    void a_failed_process_action_shows_the_line_and_its_message() {
        assertEquals(LINE + " Reason: the ledger is locked", actionResult("processes", RETRY, 500, FAILURE));
    }

    @Test
    void a_failed_issue_action_shows_the_line_and_its_message() {
        assertEquals(LINE + " Reason: the ledger is locked", actionResult("issuesDesk", DECIDE, 500, FAILURE));
    }

    @Test
    void a_failure_without_a_message_shows_the_line_alone() {
        assertEquals(LINE, actionResult("jobs", TRIGGER, 500, TEXTLESS));
    }

    @Test
    void a_proxys_page_shows_the_line_alone() {
        assertEquals(LINE, actionResult("processes", RETRY, 502, "<html><body>Bad Gateway</body></html>"));
    }

    @Test
    void a_refusal_keeps_its_sentence_whole() {
        assertEquals("This process instance has no failed step to retry.",
                actionResult("processes", RETRY, 409,
                        "{\"status\":409,\"error\":\"Conflict\",\"message\":\"This process instance has no failed step to retry.\","
                                + "\"messageKey\":\"application-core:refusals.bpm.nothingToRetry\"}"));
    }

    /**
     * An action on one of several failed steps names its job in the request and the step in the answer.
     */
    @Test
    void an_action_on_one_failed_step_names_it() {
        String incident = "{ id: 'job-2', elementId: 'reserve', elementName: 'Reserve' }";
        try (Context context = load(200, "[]")) {
            context.eval("js", "Alpine.store('overview', { refresh: function () {} }); " + RETRY.replace("'RETRY'", "'SKIP', " + incident)
                    + ".then(() => { __result = Alpine.store('processes').actionResult.text; });");
            assertEquals("The step \"Reserve\" was submitted to be skipped.", context.eval("js", "__result")
                                                                                     .asString());
            assertEquals("{\"action\":\"SKIP\",\"jobId\":\"job-2\"}", context.eval("js", "__posted")
                                                                             .asString());
        }
    }

    /**
     * The text of the store's action result once the action's request answered this status and body.
     */
    private static String actionResult(String store, String action, int status, String body) {
        try (Context context = load(status, body)) {
            context.eval("js", action + ".then(() => { __result = Alpine.store('" + store + "').actionResult.text; });");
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
                var __init = [];
                var document = { addEventListener: function (name, listener) { if (name === 'alpine:init') __init.push(listener); } };
                var console = { error: function () {}, warn: function () {}, log: function () {} };
                var Alpine = { stores: {}, reactive: function (value) { return value; }, store: function (name, value) {
                  if (value !== undefined) this.stores[name] = value;
                  return this.stores[name];
                } };
                // T() in the default language: the baked fallback, interpolated.
                var T = function (key, fallback, options) {
                  return String(fallback).replace(/\\{\\{\\s*(\\w+)\\s*\\}\\}/g, function (match, name) {
                    return options && options[name] !== undefined ? options[name] : match;
                  });
                };
                // Every request answers with the status and body the test gives.
                var __posted = null;
                var fetch = function (url, options) {
                  if (options && options.body) __posted = options.body;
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
        context.eval("js", read("/META-INF/dirigible/monitoring/js/services/ops.js"));
        context.eval("js", read("/META-INF/dirigible/monitoring/js/stores/jobs.js"));
        context.eval("js", read("/META-INF/dirigible/monitoring/js/stores/processes.js"));
        context.eval("js", read("/META-INF/dirigible/monitoring/js/stores/issuesDesk.js"));
        context.eval("js", "__init.forEach(function (listener) { listener(); });");
        return context;
    }

    private static String read(String resource) {
        try (InputStream in = MonitoringShellFailureMessageIT.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read " + resource, ex);
        }
    }
}
