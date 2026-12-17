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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The shared workspace label names the authoritative tenant without changing selection or
 * visibility.
 */
class WorkspaceContextLabelIT {

    @ParameterizedTest
    @ValueSource(strings = {"en-US", "bg-BG"})
    void theWorkspaceNameIsExplicitInEachShippedLanguage(String locale) {
        try (Context context = load(locale)) {
            context.eval("js", "tenant.current = { id: 'north', name: 'North office' };");
            String expected = locale.equals("bg-BG") ? "Работно пространство: North office" : "Workspace: North office";
            assertEquals(expected, eval(context, "tenant.accessibleLabel"));
            assertEquals("North office", eval(context, "tenant.label"));
        }
    }

    @Test
    void anUnnamedWorkspaceKeepsItsAuthoritativeIdentifier() {
        try (Context context = load("en-US")) {
            context.eval("js", "tenant.current = { id: 'workspace-17' };");
            assertEquals("Workspace: workspace-17", eval(context, "tenant.accessibleLabel"));
        }
    }

    @Test
    void aDifferentWorkspaceUpdatesTheLabelWithoutKeepingThePreviousName() {
        try (Context context = load("en-US")) {
            context.eval("js", "tenant.current = { id: 'north', name: 'North office' };");
            assertEquals("Workspace: North office", eval(context, "tenant.accessibleLabel"));
            context.eval("js", "tenant.current = { id: 'south', name: 'South office' };");
            assertEquals("Workspace: South office", eval(context, "tenant.accessibleLabel"));
        }
    }

    @Test
    void anUnloadedWorkspaceIsNotInventedOrShown() {
        try (Context context = load("en-US")) {
            assertEquals("", eval(context, "tenant.label"));
            assertEquals("false", eval(context, "tenant.visible"));
        }
    }

    @Test
    void theExistingMultitenantVisibilityRuleIsPreserved() {
        try (Context context = load("en-US")) {
            context.eval("js", "tenant.loaded = true; tenant.current = { id: 'north', name: 'North office' };");
            assertEquals("false", eval(context, "tenant.visible"));
            context.eval("js", "tenant.multitenant = true;");
            assertEquals("true", eval(context, "tenant.visible"));
        }
    }

    private static Context load(String locale) {
        Context context = Context.newBuilder("js")
                                 .allowAllAccess(true)
                                 .option("engine.WarnInterpreterOnly", "false")
                                 .build();
        context.getBindings("js")
               .putMember("catalogJson", read("/META-INF/dirigible/application-core/i18n/" + locale + "/shell.json"));
        context.eval("js", """
                var catalog = JSON.parse(catalogJson);
                var tenant;
                var document = { addEventListener: function (type, listener) { if (type === 'alpine:init') listener(); } };
                var Alpine = { store: function (name, value) { if (value) tenant = value; return tenant; } };
                var App = { utils: { shellT: function (key, fallback, options) {
                  var text = key.split('.').reduce(function (value, part) { return value && value[part]; }, catalog) || fallback;
                  return text.split('{{name}}').join(options.name);
                } } };
                """);
        context.eval("js", read("/META-INF/dirigible/application-core/shell/js/stores/tenant.js"));
        return context;
    }

    private static String eval(Context context, String expression) {
        return context.eval("js", expression)
                      .toString();
    }

    private static String read(String resource) {
        try (InputStream in = WorkspaceContextLabelIT.class.getResourceAsStream(resource)) {
            if (in == null)
                throw new IllegalStateException("Missing classpath resource: " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read " + resource, ex);
        }
    }
}
