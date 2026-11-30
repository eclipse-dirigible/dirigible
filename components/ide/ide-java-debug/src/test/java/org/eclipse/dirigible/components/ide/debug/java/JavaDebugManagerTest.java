/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.debug.java;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.InetAddress;
import java.net.InetSocketAddress;

import org.junit.jupiter.api.Test;

/** The debugger connects to the DAP server on the loopback address the debug plugin binds. */
class JavaDebugManagerTest {

    @Test
    void theDapServerIsReachedOnTheLoopbackAddress() {
        assertEquals(new InetSocketAddress(InetAddress.getLoopbackAddress(), 4711), JavaDebugManager.dapServerAddress(4711));
    }
}
