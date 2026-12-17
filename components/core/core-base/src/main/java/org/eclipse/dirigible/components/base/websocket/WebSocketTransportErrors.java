/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.websocket;

import java.io.EOFException;
import java.nio.channels.ClosedChannelException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import org.springframework.web.socket.WebSocketSession;

/**
 * Tells a client that went away from a real transport failure, in the {@code handleTransportError}
 * of a websocket handler.
 */
public final class WebSocketTransportErrors {

    private WebSocketTransportErrors() {}

    /**
     * Whether a transport error only means that the client is gone: it closed its socket, or its
     * connection ended. That is the case when the session is no longer open, or when an
     * {@link EOFException} or a {@link ClosedChannelException} is in the error's cause chain.
     *
     * @param session the session the error was reported on
     * @param error the transport error
     * @return true if the client is gone, false for a real transport failure
     */
    public static boolean isClientGone(WebSocketSession session, Throwable error) {
        if (!session.isOpen()) {
            return true;
        }
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = error; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof EOFException || cause instanceof ClosedChannelException) {
                return true;
            }
        }
        return false;
    }

}
