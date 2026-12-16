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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Bridges browser WebSocket sessions to a single DAP (Debug Adapter Protocol) TCP socket.
 *
 * <p>
 * Messages from the browser arrive as raw JSON over WebSocket; this bridge prepends the
 * {@code Content-Length} header required by the DAP wire format before forwarding to the DAP
 * server. In the opposite direction, Content-Length-framed messages from the DAP server are
 * stripped of their headers and broadcast as raw JSON to all open WebSocket sessions.
 */
public class JavaDebugBridge {

    private static final Logger logger = LoggerFactory.getLogger(JavaDebugBridge.class);

    private final Socket dapSocket;
    private final OutputStream dapOut;
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * Virtual path prefix sent by the browser in {@code setBreakpoints} source paths, e.g.
     * {@code /workspace/} (the workspace name with surrounding slashes).
     */
    private final String virtualPathPrefix;
    /**
     * Real filesystem path prefix that replaces {@link #virtualPathPrefix} when forwarding
     * {@code setBreakpoints} to the DAP server, e.g.
     * {@code /home/user/.../repository/root/users/admin/workspace/}.
     */
    private final String realPathPrefix;
    /**
     * The live workspace directory ({@link #realPathPrefix} as a {@link Path}). Its direct children are
     * the projects; a git-backed project is a symlink into the repository's {@code .git} store, so the
     * real (canonical) filesystem path the DAP server reports for a source goes through
     * {@code .git/admin/workspace/<repo>/<project>/...} and never matches {@link #realPathPrefix} by a
     * plain prefix replace. Inbound translation resolves each child's real path to invert that.
     */
    private final Path workspaceRoot;

    /**
     * The JDWP port of the last {@code attach} request the browser sent, for classifying its failure.
     */
    private volatile int attachPort;

    JavaDebugBridge(Socket dapSocket, String virtualPathPrefix, String realPathPrefix) throws IOException {
        this.dapSocket = dapSocket;
        this.dapOut = dapSocket.getOutputStream();
        this.virtualPathPrefix = virtualPathPrefix;
        this.realPathPrefix = realPathPrefix;
        this.workspaceRoot = Paths.get(realPathPrefix);
        startDapReader();
    }

    public void addSession(WebSocketSession session) {
        sessions.put(session.getId(), session);
        logger.debug("[java-debug] Session {} attached (total: {})", session.getId(), sessions.size());
    }

    public void removeSession(String sessionId) {
        sessions.remove(sessionId);
        logger.debug("[java-debug] Session {} detached (total: {})", sessionId, sessions.size());
    }

    public boolean hasSession(String sessionId) {
        return sessions.containsKey(sessionId);
    }

    public boolean hasSessions() {
        return !sessions.isEmpty();
    }

    public boolean isAlive() {
        return !dapSocket.isClosed() && dapSocket.isConnected();
    }

    public synchronized void sendToDap(String json) {
        if (!isAlive()) {
            logger.warn("[java-debug] DAP socket is closed, dropping message");
            return;
        }
        try {
            rememberAttachPort(json);
            byte[] body = translateSourcePaths(json).getBytes(StandardCharsets.UTF_8);
            String header = "Content-Length: " + body.length + "\r\n\r\n";
            dapOut.write(header.getBytes(StandardCharsets.UTF_8));
            dapOut.write(body);
            dapOut.flush();
        } catch (IOException e) {
            logger.error("[java-debug] Error writing to DAP socket", e);
        }
    }

    public void destroy() {
        // Send a graceful disconnect so the DAP server detaches rather than terminates the
        // debuggee JVM. Without this the adapter calls VM.exit() when it sees the socket close,
        // which kills the Dirigible process and makes the JDWP port unavailable for reconnect.
        boolean sent = false;
        synchronized (this) {
            if (isAlive()) {
                try {
                    byte[] body =
                            "{\"type\":\"request\",\"seq\":99999,\"command\":\"disconnect\",\"arguments\":{\"restart\":false,\"terminateDebuggee\":false}}".getBytes(
                                    StandardCharsets.UTF_8);
                    dapOut.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    dapOut.write(body);
                    dapOut.flush();
                    sent = true;
                } catch (Exception ignored) {
                }
            }
        }
        if (sent) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ie) {
                Thread.currentThread()
                      .interrupt();
            }
        }
        try {
            dapSocket.close();
        } catch (IOException ignored) {
        }
    }

    /**
     * Translates the {@code source.path} field in DAP {@code setBreakpoints} requests from the virtual
     * workspace path the browser uses to the real filesystem path the DAP server needs. All other
     * messages are returned unchanged.
     */
    private String translateSourcePaths(String json) {
        if (!json.contains("setBreakpoints")) {
            return json;
        }
        try {
            JsonNode root = mapper.readTree(json);
            if (!"setBreakpoints".equals(root.path("command")
                                             .asText())) {
                return json;
            }
            JsonNode source = root.path("arguments")
                                  .path("source");
            if (!source.isObject()) {
                return json;
            }
            String path = source.path("path")
                                .asText(null);
            if (path == null || !path.startsWith(virtualPathPrefix)) {
                return json;
            }
            String relative = path.substring(virtualPathPrefix.length());
            ((ObjectNode) source).put("path", realPathPrefix + relative);
            logger.debug("[java-debug] Translated breakpoint path {} → {}", path, realPathPrefix + relative);
            return mapper.writeValueAsString(root);
        } catch (Exception e) {
            logger.warn("[java-debug] Could not translate breakpoint source path", e);
            return json;
        }
    }

    /**
     * Translates {@code source.path} fields in DAP responses/events (e.g. {@code stackTrace} frames)
     * coming back from the DAP server from the real filesystem path to the virtual workspace path the
     * browser opens (the inverse of {@link #translateSourcePaths}). Without this, a source under a
     * git-backed project reaches the browser as the canonical
     * {@code .../.git/admin/workspace/<repo>/<project>/...} path; the editor's naive
     * {@code lastIndexOf('/<workspace>/')} mapping then yields a doubled path
     * ({@code /<workspace>/<project>/<project>/...}) that 404s, so the editor tab opens and immediately
     * closes. All non-source messages and paths outside the workspace (e.g. JDK sources) are unchanged.
     */
    private String translateSourcePathsToVirtual(String json) {
        if (!json.contains("\"source\"") || !json.contains("\"path\"")) {
            return json;
        }
        try {
            Map<Path, String> entries = workspaceEntries();
            if (entries.isEmpty()) {
                return json;
            }
            JsonNode root = mapper.readTree(json);
            boolean changed = rewriteSourceNodes(root, entries);
            return changed ? mapper.writeValueAsString(root) : json;
        } catch (Exception e) {
            logger.warn("[java-debug] Could not translate inbound source path", e);
            return json;
        }
    }

    /**
     * Maps each direct child of the live workspace directory to its canonical (symlink-resolved) real
     * path, so a real source path reported by the DAP server can be matched back to a workspace project
     * regardless of whether that project is a plain directory or a git symlink into the {@code .git}
     * store.
     */
    private Map<Path, String> workspaceEntries() {
        Map<Path, String> map = new LinkedHashMap<>();
        if (!Files.isDirectory(workspaceRoot)) {
            return map;
        }
        try (Stream<Path> children = Files.list(workspaceRoot)) {
            children.forEach(child -> {
                try {
                    map.put(child.toRealPath(), child.getFileName()
                                                     .toString());
                } catch (IOException ignored) {
                    // Unreadable/broken entry — skip it.
                }
            });
        } catch (IOException e) {
            logger.warn("[java-debug] Could not list workspace {}", workspaceRoot, e);
        }
        return map;
    }

    private String toVirtualPath(String realPath, Map<Path, String> entries) {
        if (realPath == null || realPath.isBlank()) {
            return null;
        }
        String raw = realPath;
        try {
            if (raw.startsWith("file:")) {
                raw = Paths.get(URI.create(raw))
                           .toString();
            }
        } catch (Exception ignored) {
            // Not a URI — treat as a plain path.
        }
        Path target;
        try {
            target = Paths.get(raw)
                          .toRealPath();
        } catch (IOException e) {
            target = Paths.get(raw)
                          .toAbsolutePath()
                          .normalize();
        }
        for (Map.Entry<Path, String> entry : entries.entrySet()) {
            Path childReal = entry.getKey();
            if (target.startsWith(childReal)) {
                String relative = childReal.relativize(target)
                                           .toString()
                                           .replace('\\', '/');
                return virtualPathPrefix + entry.getValue() + (relative.isEmpty() ? "" : "/" + relative);
            }
        }
        return null;
    }

    private boolean rewriteSourceNodes(JsonNode node, Map<Path, String> entries) {
        boolean changed = false;
        if (node.isObject()) {
            ObjectNode obj = (ObjectNode) node;
            JsonNode source = obj.get("source");
            if (source != null && source.isObject()) {
                JsonNode pathNode = source.get("path");
                if (pathNode != null && pathNode.isTextual()) {
                    String virtual = toVirtualPath(pathNode.asText(), entries);
                    if (virtual != null) {
                        ((ObjectNode) source).put("path", virtual);
                        changed = true;
                    }
                }
            }
            for (JsonNode child : obj) {
                changed |= rewriteSourceNodes(child, entries);
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                changed |= rewriteSourceNodes(child, entries);
            }
        }
        return changed;
    }

    private void startDapReader() {
        Thread t = new Thread(() -> {
            try {
                InputStream in = dapSocket.getInputStream();
                while (isAlive()) {
                    int len = readContentLength(in);
                    if (len < 0) {
                        break;
                    }
                    byte[] body = in.readNBytes(len);
                    if (body.length == 0) {
                        break;
                    }
                    broadcast(translateSourcePathsToVirtual(describeAttachFailure(new String(body, StandardCharsets.UTF_8))));
                }
            } catch (IOException e) {
                if (isAlive()) {
                    logger.error("[java-debug] Error reading from DAP socket", e);
                }
            }
            logger.info("[java-debug] DAP reader thread exited");
        }, "java-debug-dap-reader");
        t.setDaemon(true);
        t.start();
    }

    private void rememberAttachPort(String json) {
        if (!json.contains("\"attach\"")) {
            return;
        }
        try {
            JsonNode root = mapper.readTree(json);
            if ("attach".equals(root.path("command")
                                    .asString())) {
                attachPort = root.path("arguments")
                                 .path("port")
                                 .asInt(0);
            }
        } catch (Exception e) {
            logger.warn("[java-debug] Could not read the port of an attach request", e);
        }
    }

    /**
     * Adds {@code dirigibleFailure: {code, port}} to a failed {@code attach} response, because the
     * debug adapter words every failure alike; the view words the sentence from the code. The adapter's
     * own message stays in the response and is logged here.
     */
    private String describeAttachFailure(String json) {
        if (!json.contains("\"attach\"")) {
            return json;
        }
        try {
            JsonNode root = mapper.readTree(json);
            if (!"response".equals(root.path("type")
                                       .asString())
                    || !"attach".equals(root.path("command")
                                            .asString())
                    || root.path("success")
                           .asBoolean(true)) {
                return json;
            }
            int port = attachPort;
            AttachFailure failure = AttachFailure.classify(port);
            logger.warn("[java-debug] Attach to port {} failed ({}): {}", port, failure, root.path("message")
                                                                                             .asString());
            ObjectNode detail = ((ObjectNode) root).putObject("dirigibleFailure");
            detail.put("code", failure.name());
            detail.put("port", port);
            return mapper.writeValueAsString(root);
        } catch (Exception e) {
            logger.warn("[java-debug] Could not describe a failed attach", e);
            return json;
        }
    }

    private void broadcast(String json) {
        TextMessage msg = new TextMessage(json);
        sessions.values()
                .forEach(session -> {
                    try {
                        if (session.isOpen()) {
                            synchronized (session) {
                                session.sendMessage(msg);
                            }
                        }
                    } catch (IOException e) {
                        logger.warn("[java-debug] Error sending to session {}", session.getId(), e);
                    }
                });
    }

    /**
     * Reads DAP {@code Content-Length} headers until the blank separator line, then returns the
     * content-length value, or {@code -1} on EOF or parse error.
     */
    private static int readContentLength(InputStream in) throws IOException {
        int contentLength = -1;
        StringBuilder line = new StringBuilder();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\r') {
                int next = in.read();
                if (next == -1) {
                    return -1;
                }
                String header = line.toString()
                                    .trim();
                line.setLength(0);
                if (header.isEmpty()) {
                    return contentLength;
                }
                int colon = header.indexOf(':');
                if (colon > 0 && header.substring(0, colon)
                                       .equalsIgnoreCase("Content-Length")) {
                    try {
                        contentLength = Integer.parseInt(header.substring(colon + 1)
                                                               .trim());
                    } catch (NumberFormatException ignored) {
                        // Malformed Content-Length — keep scanning; the outer loop will return -1.
                    }
                }
            } else {
                line.append((char) b);
            }
        }
        return -1;
    }
}
