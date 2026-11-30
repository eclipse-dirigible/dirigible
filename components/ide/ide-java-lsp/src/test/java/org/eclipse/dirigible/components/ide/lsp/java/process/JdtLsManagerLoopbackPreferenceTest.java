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

import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;

/**
 * JDT.LS is started with this JVM's loopback preference, so the debug adapter binds the loopback
 * address the debugger connects to.
 */
class JdtLsManagerLoopbackPreferenceTest {

    @Test
    void thePreferenceIsPassedOnWhenSet() {
        Properties properties = new Properties();
        properties.setProperty("java.net.preferIPv6Addresses", "true");
        assertEquals(List.of("-Djava.net.preferIPv6Addresses=true"), JdtLsManager.loopbackPreferenceArguments(properties));
    }

    @Test
    void nothingIsPassedWhenItIsNotSet() {
        assertEquals(List.of(), JdtLsManager.loopbackPreferenceArguments(new Properties()));
    }
}
