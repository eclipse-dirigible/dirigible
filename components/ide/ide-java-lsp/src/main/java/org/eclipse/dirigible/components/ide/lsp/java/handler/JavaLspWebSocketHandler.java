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

import org.eclipse.dirigible.components.base.websocket.WebSocketTransportErrors;
import org.eclipse.dirigible.components.ide.lsp.java.process.EditorSessions;
import org.eclipse.dirigible.components.ide.lsp.java.process.JdtLsInstance;
import org.eclipse.dirigible.components.ide.lsp.java.process.JdtLsManager;
import org.eclipse.dirigible.components.ide.lsp.java.process.LanguageServerCapacityException;
import org.eclipse.dirigible.components.ide.lsp.java.process.UnknownWorkspaceException;
import org.eclipse.dirigible.components.workspace.domain.InvalidWorkspacePathException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Spring WebSocket handler that bridges browser LSP clients to a per-workspace JDT Language Server
 * process managed by {@link JdtLsManager}.
 *
 * <p>
 * Expected WebSocket URL: {@code /websockets/ide/java-lsp?workspace=<ws>}
 *
 * <p>
 * The {@code project} query parameter is accepted but optional; it is only used for logging. A
 * single JDT.LS instance covers the entire workspace so that sibling projects can resolve
 * cross-project references.
 *
 * <p>
 * A session is served only over one of the caller's own existing workspaces. Every session that is
 * not served is closed with a reason the editor shows: {@code 1008} for a workspace that is not the
 * caller's, {@code 1013} when the server is not available or there is no room for another one, and
 * {@code 1011} when it fails to start or stops.
 */
@Component
@ConditionalOnProperty(name = "java.lsp.enabled", havingValue = "true", matchIfMissing = true)
public class JavaLspWebSocketHandler extends TextWebSocketHandler {

    private static final Logger logger = LoggerFactory.getLogger(JavaLspWebSocketHandler.class);

    /** The reason a session is closed with when its language server could not be started. */
    static final String START_FAILED_REASON = "The Java language server could not be started - see the server log";

    private final JdtLsManager manager;

    public JavaLspWebSocketHandler(JdtLsManager manager) {
        this.manager = manager;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String username = resolveUsername(session);
        String workspace = queryParam(session, "workspace");
        String project = queryParam(session, "project");

        if (workspace == null) {
            logger.warn("[java-lsp] Missing 'workspace' query param — closing session {}", session.getId());
            EditorSessions.close(session, CloseStatus.POLICY_VIOLATION, "Missing 'workspace'");
            return;
        }

        if (project != null) {
            logger.debug("[java-lsp] Session {} opened for workspace={} project={}", session.getId(), sanitize(workspace),
                    sanitize(project));
        }

        try {
            JdtLsInstance instance = manager.getOrStart(username, workspace);
            instance.addSession(session);
        } catch (InvalidWorkspacePathException | UnknownWorkspaceException refused) {
            logger.warn("[java-lsp] Refused session {} of {}: {}", session.getId(), sanitize(username), sanitize(refused.getMessage()),
                    refused);
            EditorSessions.close(session, CloseStatus.POLICY_VIOLATION, refused.getMessage());
        } catch (LanguageServerCapacityException | IllegalStateException unavailable) {
            logger.warn("[java-lsp] No JDT.LS for {}/{}: {}", sanitize(username), sanitize(workspace), unavailable.getMessage(),
                    unavailable);
            EditorSessions.close(session, CloseStatus.SERVICE_OVERLOAD, unavailable.getMessage());
        } catch (Exception e) {
            logger.error("[java-lsp] Failed to get/start JDT.LS instance for {}/{}", sanitize(username), sanitize(workspace), e);
            EditorSessions.close(session, CloseStatus.SERVER_ERROR, START_FAILED_REASON);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        JdtLsInstance instance = manager.findForSession(session.getId());
        if (instance != null) {
            instance.sendToProcess(message.getPayload());
        } else {
            logger.warn("[java-lsp] Received message from unknown session {}", session.getId());
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable error) {
        if (WebSocketTransportErrors.isClientGone(session, error)) {
            logger.debug("[java-lsp] Session {} ended by the client: {}", session.getId(), error.toString(), error);
            return;
        }
        logger.warn("[java-lsp] Transport error on session {}: {}", session.getId(), error.toString(), error);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        logger.debug("[java-lsp] Session {} closed: {}", session.getId(), status);
        JdtLsInstance instance = manager.findForSession(session.getId());
        if (instance != null) {
            instance.removeSession(session.getId());
        }
    }

    // -------------------------------------------------------------------------

    private static String resolveUsername(WebSocketSession session) {
        if (session.getPrincipal() != null) {
            return session.getPrincipal()
                          .getName();
        }
        return "anonymous";
    }

    private static String sanitize(String value) {
        return value == null ? null : value.replaceAll("[\r\n\t]", "_");
    }

    private static String queryParam(WebSocketSession session, String name) {
        URI uri = session.getUri();
        if (uri == null)
            return null;
        String query = uri.getQuery();
        if (query == null)
            return null;
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && kv[0].equals(name)) {
                return URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
