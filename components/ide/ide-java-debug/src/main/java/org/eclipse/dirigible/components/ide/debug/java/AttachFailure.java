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

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * Why a DAP {@code attach} to the JDWP port failed. The debug adapter words every such failure the
 * same way ("Failed to attach to ... (attach timeout ...)"), so the cause is found by trying the
 * port itself: nothing listens, something listens but did not accept the debugger, or nothing
 * answers.
 */
enum AttachFailure {

    /** Nothing listens on the port: the JVM was not started with a JDWP agent on it. */
    NO_AGENT,

    /**
     * A process listens on the port but the adapter could not attach (not JDWP, or already attached).
     */
    ATTACH_REFUSED,

    /** The port did not answer in time. */
    TIMEOUT,

    /** The port could not be tried. */
    UNKNOWN;

    private static final int PROBE_TIMEOUT_MILLIS = 2000;

    /**
     * Finds the cause of a failed attach.
     *
     * @param port the JDWP port the attach asked for
     * @return the cause
     */
    static AttachFailure classify(int port) {
        try (Socket probe = new Socket()) {
            probe.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), PROBE_TIMEOUT_MILLIS);
            return ATTACH_REFUSED;
        } catch (ConnectException e) {
            return NO_AGENT;
        } catch (SocketTimeoutException e) {
            return TIMEOUT;
        } catch (IOException e) {
            return UNKNOWN;
        }
    }
}
