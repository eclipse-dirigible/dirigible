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

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

/**
 * A language server process that ends on its own closes the editor sessions it serves with a
 * reason, and a session attached after it ended is closed at once instead of left open and silent.
 */
class JdtLsInstanceExitTest {

    @TempDir
    Path workspace;

    @Test
    void closesAnAttachedSessionWhenTheProcessFailsToStart() throws Exception {
        Process process = failingJvm();
        JdtLsInstance instance = new JdtLsInstance(process, "file:///workspace/ws/", workspace.toUri()
                                                                                              .toString(),
                workspace, LanguageServerMemory.MIB, "admin/ws");
        WebSocketSession session = session("attached");

        instance.addSession(session);

        verify(session, timeout(30_000)).close(argThat(JdtLsInstanceExitTest::stoppedUnexpectedly));
    }

    @Test
    void closesASessionAttachedAfterTheProcessEnded() throws Exception {
        Process process = failingJvm();
        JdtLsInstance instance = new JdtLsInstance(process, "file:///workspace/ws/", workspace.toUri()
                                                                                              .toString(),
                workspace, LanguageServerMemory.MIB, "admin/ws");
        process.waitFor(30, TimeUnit.SECONDS);
        WebSocketSession early = session("early");
        instance.addSession(early);
        verify(early, timeout(30_000)).close(argThat(JdtLsInstanceExitTest::stoppedUnexpectedly));

        WebSocketSession late = session("late");
        instance.addSession(late);

        verify(late).close(argThat(JdtLsInstanceExitTest::stoppedUnexpectedly));
    }

    /** A JVM started with a heap size it refuses, as JDT.LS was with a malformed configured heap. */
    private static Process failingJvm() throws Exception {
        String java = ProcessHandle.current()
                                   .info()
                                   .command()
                                   .orElse("java");
        return new ProcessBuilder(java, "-Xmxnot-a-size", "-version").start();
    }

    private static WebSocketSession session(String id) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        return session;
    }

    private static boolean stoppedUnexpectedly(CloseStatus status) {
        return status.getCode() == CloseStatus.SERVER_ERROR.getCode() && JdtLsInstance.STOPPED_REASON.equals(status.getReason());
    }
}
