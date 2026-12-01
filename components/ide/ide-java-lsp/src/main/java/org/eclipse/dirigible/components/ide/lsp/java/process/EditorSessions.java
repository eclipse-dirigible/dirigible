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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Closes an editor's language-server session with a reason the editor shows. A WebSocket close
 * frame carries at most 123 bytes of reason, so a longer one is cut at a character boundary.
 */
public final class EditorSessions {

    private static final Logger logger = LoggerFactory.getLogger(EditorSessions.class);

    /** The most bytes of reason a close frame carries. */
    static final int MAX_REASON_BYTES = 123;

    private EditorSessions() {}

    /**
     * Closes the session with the given status and reason.
     *
     * @param session the editor's session
     * @param status the close status
     * @param reason why it is closed, as the editor shows it
     */
    public static void close(WebSocketSession session, CloseStatus status, String reason) {
        try {
            session.close(status.withReason(fit(reason)));
        } catch (IOException | IllegalStateException e) {
            logger.debug("[java-lsp] Could not close session {}", session.getId(), e);
        }
    }

    /**
     * Cuts a reason to what a close frame carries.
     *
     * @param reason the reason
     * @return the reason, at most {@link #MAX_REASON_BYTES} bytes of UTF-8
     */
    static String fit(String reason) {
        if (reason == null) {
            return "";
        }
        // Every character takes at least one byte, so nothing past the byte limit can stay.
        String fitted = reason;
        if (fitted.length() > MAX_REASON_BYTES) {
            int end = Character.isHighSurrogate(fitted.charAt(MAX_REASON_BYTES - 1)) ? MAX_REASON_BYTES - 1 : MAX_REASON_BYTES;
            fitted = fitted.substring(0, end);
        }
        while (fitted.getBytes(StandardCharsets.UTF_8).length > MAX_REASON_BYTES) {
            fitted = fitted.substring(0, fitted.offsetByCodePoints(fitted.length(), -1));
        }
        return fitted;
    }
}
