/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.transfer.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;

import org.eclipse.dirigible.components.data.transfer.service.DataTransferService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.WebSocketSession;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.read.ListAppender;

/**
 * dirigible #9712: a client that dropped its connection is logged at DEBUG, a real transport
 * failure at ERROR, both with their throwable.
 */
class DataTransferWebsocketHandlerTest {

    private final DataTransferWebsocketHandler handler = new DataTransferWebsocketHandler(mock(DataTransferService.class));

    private ListAppender<ILoggingEvent> appender;
    private Logger logger;
    private Level level;

    @BeforeEach
    void captureTheLog() {
        logger = (Logger) LoggerFactory.getLogger(DataTransferWebsocketHandler.class);
        level = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void releaseTheLog() {
        logger.detachAppender(appender);
        logger.setLevel(level);
        appender.stop();
    }

    @Test
    void aClientThatDroppedItsConnectionIsLoggedAtDebugWithItsThrowable() throws Exception {
        IOException error = new IOException("Broken pipe");

        handler.handleTransportError(openSession(), error);

        assertLoggedOnce(Level.DEBUG, error);
    }

    @Test
    void aRealTransportFailureIsLoggedAtErrorWithItsThrowable() throws Exception {
        IOException error = new IOException("No space left on device");

        handler.handleTransportError(openSession(), error);

        assertLoggedOnce(Level.ERROR, error);
    }

    private void assertLoggedOnce(Level expected, Throwable error) {
        assertEquals(1, appender.list.size());
        ILoggingEvent event = appender.list.get(0);
        assertEquals(expected, event.getLevel());
        assertSame(error, ((ThrowableProxy) event.getThrowableProxy()).getThrowable());
    }

    private static WebSocketSession openSession() {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("session-1");
        when(session.isOpen()).thenReturn(true);
        return session;
    }

}
