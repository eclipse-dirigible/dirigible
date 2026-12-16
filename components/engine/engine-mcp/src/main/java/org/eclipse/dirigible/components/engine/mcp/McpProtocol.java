/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import java.util.List;

/**
 * The names the Model Context Protocol fixes: revisions, methods, headers, the keys of a request's
 * {@code _meta} and the JSON-RPC error codes.
 *
 * <p>
 * Two eras are served. Revision {@value #MODERN} is stateless: every request names its revision in
 * {@code _meta} and in a header, and {@code server/discover} replaces the handshake. The revisions
 * before it open with {@code initialize}; they are answered without a session, which they allow.
 */
final class McpProtocol {

    /** The stateless revision. */
    static final String MODERN = "2026-07-28";

    /** The revisions that open with {@code initialize}, newest first. */
    static final List<String> LEGACY = List.of("2025-11-25", "2025-06-18");

    /** Every revision served, newest first. */
    static final List<String> SUPPORTED = List.of(MODERN, "2025-11-25", "2025-06-18");

    static final String METHOD_DISCOVER = "server/discover";
    static final String METHOD_INITIALIZE = "initialize";
    static final String METHOD_PING = "ping";
    static final String METHOD_TOOLS_LIST = "tools/list";
    static final String METHOD_TOOLS_CALL = "tools/call";

    static final String HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version";
    static final String HEADER_METHOD = "Mcp-Method";
    static final String HEADER_NAME = "Mcp-Name";

    static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";
    static final String META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities";
    static final String META_SERVER_INFO = "io.modelcontextprotocol/serverInfo";

    static final int PARSE_ERROR = -32700;
    static final int INVALID_REQUEST = -32600;
    static final int METHOD_NOT_FOUND = -32601;
    static final int INVALID_PARAMS = -32602;
    static final int HEADER_MISMATCH = -32020;
    static final int UNSUPPORTED_PROTOCOL_VERSION = -32022;

    private McpProtocol() {}

}
