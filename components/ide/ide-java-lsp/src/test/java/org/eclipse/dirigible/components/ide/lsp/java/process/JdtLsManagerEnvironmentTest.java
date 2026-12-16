/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.lsp.java.process;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The language server does not inherit the platform JVM's option variables, or a JDWP agent
 * switched on for the platform would start in it too and fail on the same port.
 */
class JdtLsManagerEnvironmentTest {

    @Test
    void jvmOptionVariablesAreDropped() {
        Map<String, String> environment =
                new HashMap<>(Map.of("JAVA_TOOL_OPTIONS", "-agentlib:jdwp=transport=dt_socket,server=y,address=8000", "JDK_JAVA_OPTIONS",
                        "-Xmx1g", "_JAVA_OPTIONS", "-Xms1g", "PATH", "/usr/bin"));
        JdtLsManager.withoutJvmOptionVariables(environment);
        assertEquals(Map.of("PATH", "/usr/bin"), environment);
    }

    @Test
    void theProcessBuilderIsPreparedWithoutTheVariables() {
        ProcessBuilder builder = new ProcessBuilder(List.of("java", "-version"));
        builder.environment()
               .put("JAVA_TOOL_OPTIONS", "-agentlib:jdwp=transport=dt_socket,server=y,address=8000");
        builder.environment()
               .put("PATH", "/usr/bin");

        assertSame(builder, JdtLsManager.languageServerProcess(builder));

        assertFalse(builder.environment()
                           .containsKey("JAVA_TOOL_OPTIONS"));
        assertEquals("/usr/bin", builder.environment()
                                        .get("PATH"));
        assertEquals(List.of("java", "-version"), builder.command());
    }
}
