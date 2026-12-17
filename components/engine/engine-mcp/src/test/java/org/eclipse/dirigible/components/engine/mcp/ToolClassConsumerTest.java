/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import java.util.Map;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.junit.jupiter.api.Test;

/**
 * What the developer is told at publish about the tools a controller declares (#9349): a tool that
 * is not offered, and an offered one whose answer has no schema, each in the warnings the Java
 * synchronizer puts in the Problems view on the controller's file.
 */
class ToolClassConsumerTest {

    private final ToolClassConsumer consumer = new ToolClassConsumer(new ToolCatalogue(new ControllerRouter()));

    @Test
    void anUntypedResultAndARefusedDeclarationAreReportedOnTheController() {
        consumer.beginGeneration();
        consumer.onClassLoaded(loaded(Reports.class));
        consumer.endGeneration();

        Map<String, String> warnings = consumer.warnings();
        assertThat(warnings).containsOnlyKeys(Reports.class.getName());
        String warning = warnings.get(Reports.class.getName());
        assertThat(warning).contains("The tool declared on totals has no output schema")
                           .contains("java.util.Map<java.lang.String, java.lang.Object>")
                           .contains("The tool declared on export has no output schema")
                           .contains("returns void")
                           .contains("The tool declared on secret is not offered to assistants: the method is not public")
                           .doesNotContain("declared on names")
                           .doesNotContain("declared on text");
    }

    @Test
    void aRepublishStartsOver() {
        consumer.beginGeneration();
        consumer.onClassLoaded(loaded(Reports.class));
        consumer.endGeneration();

        consumer.beginGeneration();
        consumer.endGeneration();

        assertThat(consumer.warnings()).isEmpty();
    }

    private static LoadedClass loaded(Class<?> type) {
        return new LoadedClass("shop", type.getName(), type, type.getClassLoader());
    }

    @Controller
    public static class Reports {

        @Get("/names")
        @Tool("Lists the names of the customers.")
        public List<String> names() {
            return List.of();
        }

        @Get("/text")
        @Tool("Answers a summary as text.")
        public String text() {
            return "";
        }

        @Get("/totals")
        @Tool("Answers the totals of the month.")
        public Map<String, Object> totals() {
            return Map.of();
        }

        @Get("/export")
        @Tool("Writes the export.")
        public void export() {
            // writes its answer itself
        }

        @Get("/secret")
        @Tool("Not offered.")
        Map<String, Object> secret() {
            return Map.of();
        }
    }

}
