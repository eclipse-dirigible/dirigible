/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.commons.logging;

import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.eclipse.dirigible.components.base.websocket.WebSocketTransportErrors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Console Websocket Handler.
 */
public class ConsoleWebsocketHandler extends TextWebSocketHandler {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(ConsoleWebsocketHandler.class);

    /** The open sessions. */
    private static final Map<String, WebSocketSession> OPEN_SESSIONS = new ConcurrentHashMap<String, WebSocketSession>();

    /**
     * After connection established.
     *
     * @param session the session
     * @throws Exception the exception
     */
    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        OPEN_SESSIONS.put(session.getId(), session);
        if (logger.isDebugEnabled()) {
            logger.debug(String.format("[ws:console] Session %s openned.", session.getId()));
        }
    }

    /**
     * Handle text message.
     *
     * @param session the session
     * @param message the message
     * @throws Exception the exception
     */
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        if (logger.isDebugEnabled()) {
            logger.debug(String.format("[ws:console] Session %s received message: %s.", session.getId(), message));
        }
    }

    /**
     * Handle transport error. A client that closes its socket, or whose connection ends, is not an
     * error; a real transport failure is, and is logged with its throwable.
     *
     * @param session the session
     * @param exception the exception
     * @throws Exception the exception
     */
    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception {
        if (WebSocketTransportErrors.isClientGone(session, exception)) {
            logger.debug("[ws:console] Session {} ended by the client: {}", session.getId(), exception.toString(), exception);
            return;
        }
        logger.error("[ws:console] Session {} transport error: {}", session.getId(), exception.toString(), exception);
    }

    /**
     * After connection closed.
     *
     * @param session the session
     * @param status the status
     * @throws Exception the exception
     */
    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
        if (logger.isDebugEnabled()) {
            logger.debug(String.format("[ws:console] Session %s closed because of %s", session.getId(), status.getReason()));
        }
        OPEN_SESSIONS.remove(session.getId());
    }

    /**
     * Distribute message to all the listeners.
     *
     * @param record the record
     */
    public static void distribute(ConsoleLogRecord record) {
        for (WebSocketSession session : OPEN_SESSIONS.values()) {
            synchronized (session) {
                try {
                    if (session.isOpen()) {
                        session.sendMessage(new TextMessage(GsonHelper.toJson(record)));
                    }
                } catch (IOException e) {
                    // NOT the logger, on purpose: this method is called BY the logging appender
                    // (ConsoleLoggingAppender), so logging here would re-enter it and recurse. Standard
                    // error is the one correct sink in this single place - with the cause, not just its
                    // message.
                    e.printStackTrace(System.err);
                }
            }
        }
    }

}
