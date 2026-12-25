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
import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.web.socket.WebSocketSession;

/**
 * Tells a client that went away from a real transport failure, in the {@code handleTransportError}
 * of a websocket handler.
 */
public final class WebSocketTransportErrors {

    /**
     * What the operating system says, in lower case, when the other side dropped the connection. The
     * last two are the English texts of Windows.
     */
    private static final List<String> CONNECTION_DROPPED_TEXTS = List.of("broken pipe", "connection reset",
            "an established connection was aborted", "an existing connection was forcibly closed");

    private WebSocketTransportErrors() {}

    /**
     * Whether a transport error only means that the client is gone: it closed its socket, or its
     * connection ended. That is the case when the session is no longer open, or when the error's cause
     * chain has an {@link EOFException}, a {@link ClosedChannelException}, or an {@link IOException}
     * that reports a broken pipe or a connection reset. The container reports the error before it
     * closes the session, so the session of a client that is gone can still be open.
     * <p>
     * A broken pipe and a connection reset have no exception type of their own, only the text of the
     * operating system. Windows translates that text, so on a Windows that is not in English the match
     * is best effort, and such a disconnect can still count as a real failure.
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
            if (cause instanceof EOFException || cause instanceof ClosedChannelException || isConnectionDropped(cause)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isConnectionDropped(Throwable cause) {
        if (!(cause instanceof IOException) || cause.getMessage() == null) {
            return false;
        }
        String message = cause.getMessage()
                              .toLowerCase(Locale.ROOT);
        return CONNECTION_DROPPED_TEXTS.stream()
                                       .anyMatch(message::contains);
    }

}
