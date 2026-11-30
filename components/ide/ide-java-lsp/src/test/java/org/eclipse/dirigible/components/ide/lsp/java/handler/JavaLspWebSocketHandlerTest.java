/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.lsp.java.handler;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;

import org.eclipse.dirigible.components.ide.lsp.java.process.JdtLsInstance;
import org.eclipse.dirigible.components.ide.lsp.java.process.JdtLsManager;
import org.eclipse.dirigible.components.ide.lsp.java.process.LanguageServerCapacityException;
import org.eclipse.dirigible.components.ide.lsp.java.process.UnknownWorkspaceException;
import org.eclipse.dirigible.components.workspace.domain.InvalidWorkspacePathException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

/**
 * An editor session the language server does not serve is closed with a status and a reason the
 * editor shows, never left open and silent.
 */
@ExtendWith(MockitoExtension.class)
class JavaLspWebSocketHandlerTest {

    @Mock
    private JdtLsManager manager;

    @Mock
    private WebSocketSession session;

    @Mock
    private JdtLsInstance instance;

    private JavaLspWebSocketHandler handler;

    @BeforeEach
    void handler() {
        handler = new JavaLspWebSocketHandler(manager);
        when(session.getPrincipal()).thenReturn(() -> "admin");
    }

    @Test
    void attachesASessionOverTheCallersOwnWorkspace() throws Exception {
        open("workspace");
        when(manager.getOrStart("admin", "workspace")).thenReturn(instance);

        handler.afterConnectionEstablished(session);

        verify(instance).addSession(session);
        verify(session, never()).close(any());
    }

    @Test
    void closesASessionForAWorkspaceNameOutsideTheUsersFolder() throws Exception {
        open("..%2F..%2Fetc");
        when(manager.getOrStart("admin", "../../etc")).thenThrow(
                new InvalidWorkspacePathException("Workspace name [../../etc] is refused"));

        handler.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.POLICY_VIOLATION.withReason("Workspace name [../../etc] is refused"));
    }

    @Test
    void closesASessionForAWorkspaceTheUserDoesNotHave() throws Exception {
        open("missing");
        when(manager.getOrStart("admin", "missing")).thenThrow(new UnknownWorkspaceException("missing"));

        handler.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.POLICY_VIOLATION.withReason("Workspace [missing] does not exist"));
    }

    @Test
    void closesASessionWhenThereIsNoRoomForAnotherServer() throws Exception {
        open("workspace");
        when(manager.getOrStart("admin", "workspace")).thenThrow(new LanguageServerCapacityException("Not enough memory"));

        handler.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.SERVICE_OVERLOAD.withReason("Not enough memory"));
    }

    @Test
    void closesASessionWhenTheServerCannotBeStarted() throws Exception {
        open("workspace");
        when(manager.getOrStart("admin", "workspace")).thenThrow(new java.io.IOException("cannot run program"));

        handler.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.SERVER_ERROR.withReason(JavaLspWebSocketHandler.START_FAILED_REASON));
    }

    @Test
    void closesASessionWithoutAWorkspace() throws Exception {
        when(session.getUri()).thenReturn(URI.create("ws://localhost/websockets/ide/java-lsp"));

        handler.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.POLICY_VIOLATION.withReason("Missing 'workspace'"));
        verify(manager, never()).getOrStart(anyString(), anyString());
    }

    private void open(String workspace) {
        when(session.getUri()).thenReturn(URI.create("ws://localhost/websockets/ide/java-lsp?workspace=" + workspace));
    }
}
