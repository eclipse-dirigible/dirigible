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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.EOFException;
import java.io.IOException;
import java.net.SocketException;
import java.nio.channels.ClosedChannelException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.socket.WebSocketSession;

/**
 * dirigible #9454: a client that closed its socket is not a transport failure, a real failure is.
 */
class WebSocketTransportErrorsTest {

    @Test
    void aClosedSessionMeansTheClientIsGone() {
        assertTrue(WebSocketTransportErrors.isClientGone(session(false), new IOException("Broken pipe")));
    }

    @Test
    void anEndOfStreamMeansTheClientIsGone() {
        assertTrue(WebSocketTransportErrors.isClientGone(session(true), new EOFException()));
    }

    @Test
    void aClosedChannelDeeperInTheCauseChainMeansTheClientIsGone() {
        IOException error = new IOException(new IllegalStateException(new ClosedChannelException()));

        assertTrue(WebSocketTransportErrors.isClientGone(session(true), error));
    }

    /** dirigible #9712: Tomcat reports these before it closes the session. */
    @ParameterizedTest
    @ValueSource(strings = {"Broken pipe", "Connection reset", "Connection reset by peer", "broken PIPE",
            "An established connection was aborted by the software in your host machine",
            "An existing connection was forcibly closed by the remote host"})
    void aConnectionTheClientDroppedMeansTheClientIsGoneOnAnOpenSession(String message) {
        assertTrue(WebSocketTransportErrors.isClientGone(session(true), new IOException(message)));
    }

    @Test
    void aConnectionResetDeeperInTheCauseChainMeansTheClientIsGone() {
        IllegalStateException error = new IllegalStateException("send failed", new IOException(new SocketException("Connection reset")));

        assertTrue(WebSocketTransportErrors.isClientGone(session(true), error));
    }

    @Test
    void anotherIOExceptionOnAnOpenSessionIsARealTransportError() {
        assertFalse(WebSocketTransportErrors.isClientGone(session(true), new IOException("No space left on device")));
        assertFalse(WebSocketTransportErrors.isClientGone(session(true), new IOException()));
    }

    @Test
    void theTextOfAnExceptionThatIsNoIOExceptionDoesNotCount() {
        assertFalse(WebSocketTransportErrors.isClientGone(session(true), new IllegalStateException("Connection reset")));
    }

    @Test
    void aFailureOnAnOpenSessionIsARealTransportError() {
        assertFalse(WebSocketTransportErrors.isClientGone(session(true), new IllegalStateException("The message is too big")));
    }

    @Test
    void aCauseChainThatLoopsIsWalkedOnce() {
        IOException first = new IOException("first");
        IOException second = new IOException("second", first);
        first.initCause(second);

        assertFalse(WebSocketTransportErrors.isClientGone(session(true), first));
    }

    private static WebSocketSession session(boolean open) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(open);
        return session;
    }

}
