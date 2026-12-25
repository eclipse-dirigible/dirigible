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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Answers the Model Context Protocol messages of one application, or of the group of every
 * application: discovery, the list of the tools and a tool call. A tool that reads is called; a
 * tool that writes is never called here - its call is kept as a proposal (see
 * {@link ToolProposer}). Both are served by one path, which takes a set of tools and the name the
 * server goes by. It keeps nothing between two messages - no session, no negotiated state - so any
 * instance answers any message, and a client of either era is served by what its message says.
 */
@Component
class McpServer {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private static final int OK = 200;

    private static final int BAD_REQUEST = 400;

    /** How long a client may keep what discovery answered: it changes with a release, not a publish. */
    private static final long DISCOVERY_TTL_MILLIS = 3_600_000;

    /** How long a client may keep the list of tools: a publish changes it. */
    private static final long TOOLS_TTL_MILLIS = 60_000;

    /** A header value that is not plain ASCII travels as {@code =?base64?<value>?=}. */
    private static final String BASE64_PREFIX = "=?base64?";

    private static final String BASE64_SUFFIX = "?=";

    /** Why a call of a tool with an output schema failed although its operation answered. */
    private static final String NO_STRUCTURED_VALUE = "The operation answered no value of the tool's output schema.";

    private final ToolCatalogue catalogue;

    private final ToolCaller caller;

    private final ToolProposer proposer;

    private final ToolCallGuard guard;

    McpServer(ToolCatalogue catalogue, ToolCaller caller, ToolProposer proposer, ToolCallGuard guard) {
        this.catalogue = catalogue;
        this.caller = caller;
        this.proposer = proposer;
        this.guard = guard;
    }

    /**
     * Answers one message.
     *
     * @param project the application the message is sent to
     * @param message the body of the request
     * @param request the request, which carries the caller
     * @param response the response the message is answered on
     * @return the answer
     * @throws ResponseStatusException 404 for an application that offers no tool: it has no endpoint
     */
    McpAnswer handle(String project, byte[] message, HttpServletRequest request, HttpServletResponse response) {
        List<ToolDefinition> tools = catalogue.of(project);
        if (tools.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "The application offers no tools");
        }
        return answer(project, tools, message, request, response);
    }

    /**
     * Answers one message sent to the group: the tools of every application, each named after its
     * application. The group exists while no application offers a tool, with an empty list, so a
     * connection made before the first one is published sees it with no reconnection.
     *
     * @param message the body of the request
     * @param request the request, which carries the caller and the host the group is served at
     * @param response the response the message is answered on
     * @return the answer
     */
    McpAnswer handleGroup(byte[] message, HttpServletRequest request, HttpServletResponse response) {
        return answer(request.getServerName(), catalogue.ofGroup(), message, request, response);
    }

    private McpAnswer answer(String serverName, List<ToolDefinition> tools, byte[] message, HttpServletRequest request,
            HttpServletResponse response) {
        JsonNode rpc;
        try {
            rpc = JSON.readTree(message == null ? new byte[0] : message);
        } catch (JacksonException e) {
            return error(BAD_REQUEST, null, McpProtocol.PARSE_ERROR, "Parse error");
        }
        if (rpc == null || !rpc.isObject()) {
            return error(BAD_REQUEST, null, McpProtocol.INVALID_REQUEST, "A single JSON-RPC message is expected");
        }
        JsonNode id = rpc.get("id");
        String method = text(rpc.get("method"));
        if (method == null) {
            // a response to a request this server never makes is taken and dropped
            return rpc.has("result") || rpc.has("error") ? McpAnswer.accepted()
                    : error(BAD_REQUEST, id, McpProtocol.INVALID_REQUEST, "The message names no method");
        }
        if (id == null || id.isNull()) {
            return McpAnswer.accepted();
        }

        JsonNode params = rpc.path("params");
        if (McpProtocol.METHOD_INITIALIZE.equals(method)) {
            return result(id, initialized(serverName, params));
        }
        JsonNode meta = params.path("_meta");
        String metaVersion = text(meta.get(McpProtocol.META_PROTOCOL_VERSION));
        String headerVersion = header(request, McpProtocol.HEADER_PROTOCOL_VERSION);
        boolean modern = metaVersion != null || McpProtocol.MODERN.equals(headerVersion);
        if (modern) {
            McpAnswer refusal = modernRefusal(id, method, params, metaVersion, headerVersion, request);
            if (refusal != null) {
                return refusal;
            }
        } else if (headerVersion != null && !McpProtocol.LEGACY.contains(headerVersion)) {
            return unsupportedVersion(id, headerVersion);
        }

        switch (method) {
            case McpProtocol.METHOD_DISCOVER:
                return modern ? result(id, discovered(serverName)) : methodNotFound(id);
            case McpProtocol.METHOD_PING:
                return modern ? methodNotFound(id) : result(id, NODES.objectNode());
            case McpProtocol.METHOD_TOOLS_LIST:
                return result(id, listed(tools, request, modern));
            case McpProtocol.METHOD_TOOLS_CALL:
                return called(id, tools, params, request, response, modern);
            default:
                return methodNotFound(id);
        }
    }

    /** What a stateless request has to carry, in its {@code _meta} and repeated in its headers. */
    private static McpAnswer modernRefusal(JsonNode id, String method, JsonNode params, String metaVersion, String headerVersion,
            HttpServletRequest request) {
        if (metaVersion == null) {
            return error(BAD_REQUEST, id, McpProtocol.INVALID_PARAMS, "The request names no protocol version in its _meta");
        }
        if (!McpProtocol.MODERN.equals(metaVersion)) {
            return unsupportedVersion(id, metaVersion);
        }
        if (!metaVersion.equals(headerVersion)) {
            return headerMismatch(id, McpProtocol.HEADER_PROTOCOL_VERSION, headerVersion, metaVersion);
        }
        String headerMethod = header(request, McpProtocol.HEADER_METHOD);
        if (!method.equals(headerMethod)) {
            return headerMismatch(id, McpProtocol.HEADER_METHOD, headerMethod, method);
        }
        if (!params.path("_meta")
                   .path(McpProtocol.META_CLIENT_CAPABILITIES)
                   .isObject()) {
            return error(BAD_REQUEST, id, McpProtocol.INVALID_PARAMS, "The request names no client capabilities in its _meta");
        }
        if (McpProtocol.METHOD_TOOLS_CALL.equals(method)) {
            String name = text(params.get("name"));
            String headerName = header(request, McpProtocol.HEADER_NAME);
            if (name != null && !name.equals(headerName)) {
                return headerMismatch(id, McpProtocol.HEADER_NAME, headerName, name);
            }
        }
        return null;
    }

    private static ObjectNode discovered(String serverName) {
        ObjectNode result = complete();
        ArrayNode versions = result.putArray("supportedVersions");
        McpProtocol.SUPPORTED.forEach(versions::add);
        result.set("capabilities", capabilities());
        result.putObject("_meta")
              .set(McpProtocol.META_SERVER_INFO, serverInfo(serverName));
        cached(result, DISCOVERY_TTL_MILLIS);
        return result;
    }

    /** The answer to the handshake of the earlier revisions, which opens no session here. */
    private static ObjectNode initialized(String serverName, JsonNode params) {
        String requested = text(params.get("protocolVersion"));
        ObjectNode result = NODES.objectNode();
        result.put("protocolVersion", McpProtocol.LEGACY.contains(requested) ? requested : McpProtocol.LEGACY.getFirst());
        result.set("capabilities", capabilities());
        result.set("serverInfo", serverInfo(serverName));
        return result;
    }

    private ObjectNode listed(List<ToolDefinition> tools, HttpServletRequest request, boolean modern) {
        ObjectNode result = modern ? complete() : NODES.objectNode();
        ArrayNode listed = result.putArray("tools");
        for (ToolDefinition tool : tools) {
            if (!caller.offers(tool, request)) {
                continue;
            }
            ObjectNode described = listed.addObject();
            described.put("name", tool.name());
            described.put("title", tool.title());
            described.put("description", tool.proposes() ? ToolProposer.NOTICE + tool.description() : tool.description());
            described.set("inputSchema", ToolSchemas.inputOf(tool.route()));
            ToolSchemas.outputOf(tool.route(), modern)
                       .ifPresent(schema -> described.set("outputSchema", schema));
            ObjectNode annotations = described.putObject("annotations");
            // where clients looked for it before a tool had a title of its own
            annotations.put("title", tool.title());
            annotations.put("readOnlyHint", !tool.proposes());
            if (tool.proposes()) {
                // a call stores a proposal in the platform and changes nothing in the application
                annotations.put("destructiveHint", false);
                annotations.put("idempotentHint", false);
                annotations.put("openWorldHint", false);
            }
        }
        if (modern) {
            cached(result, TOOLS_TTL_MILLIS);
        }
        return result;
    }

    private McpAnswer called(JsonNode id, List<ToolDefinition> tools, JsonNode params, HttpServletRequest request,
            HttpServletResponse response, boolean modern) {
        String name = text(params.get("name"));
        if (name == null) {
            return error(OK, id, McpProtocol.INVALID_PARAMS, "The call names no tool");
        }
        JsonNode arguments = params.get("arguments");
        if (arguments != null && arguments.isNull()) {
            arguments = null;
        }
        if (arguments != null && !arguments.isObject()) {
            return error(OK, id, McpProtocol.INVALID_PARAMS, "The arguments of the call are not an object");
        }
        ToolDefinition tool = null;
        for (ToolDefinition candidate : tools) {
            if (candidate.name()
                         .equals(name)) {
                tool = candidate;
            }
        }
        if (tool == null) {
            // counted against the rate limits like a call of a tool that exists
            Optional<ToolResult> limited = guard.unknown(name, request);
            return limited.isPresent() ? result(id, toolResult(limited.get(), Optional.empty(), modern))
                    : error(OK, id, McpProtocol.INVALID_PARAMS, "Unknown tool: " + name);
        }
        ToolDefinition called = tool;
        JsonNode given = arguments;
        boolean typed = ToolSchemas.outputOf(tool.route(), modern)
                                   .isPresent();
        ToolResult outcome = guard.call(called, request, () -> {
            // an operation that writes is never called from here: its call is kept for its person
            ToolResult answered =
                    called.proposes() ? proposer.propose(called, given, request, response) : caller.call(called, given, request, response);
            // a tool that lists an output schema owes a value it describes, on every revision
            return typed && !answered.error() && structured(answered.text(), modern).isEmpty() ? ToolResult.refused(NO_STRUCTURED_VALUE)
                    : answered;
        });
        Optional<JsonNode> structured = typed && !outcome.error() ? structured(outcome.text(), modern) : Optional.empty();
        return result(id, toolResult(outcome, structured, modern));
    }

    private ObjectNode toolResult(ToolResult outcome, Optional<JsonNode> structured, boolean modern) {
        ObjectNode result = modern ? complete() : NODES.objectNode();
        ObjectNode content = result.putArray("content")
                                   .addObject();
        content.put("type", "text");
        content.put("text", outcome.text());
        structured.ifPresent(value -> result.set("structuredContent", value));
        result.put("isError", outcome.error());
        return result;
    }

    /**
     * The answer of a tool that declares its output schema, as the value that schema describes; the
     * text block carries the same JSON for a client that reads text only. Empty when the operation
     * answered no value (a {@code null} result is a 204), or text that is no JSON value of the schema's
     * root.
     */
    private static Optional<JsonNode> structured(String text, boolean modern) {
        if (text.isEmpty()) {
            return Optional.empty();
        }
        try {
            JsonNode value = JSON.readTree(text);
            // the earlier revisions take an object only, as their output schema
            return value.isNull() || !modern && !value.isObject() ? Optional.empty() : Optional.of(value);
        } catch (JacksonException e) {
            // the operation set a JSON content type and wrote something else
            return Optional.empty();
        }
    }

    private static ObjectNode complete() {
        return NODES.objectNode()
                    .put("resultType", "complete");
    }

    /** Every answer here follows from who asks, so no cache shared between callers may keep one. */
    private static void cached(ObjectNode result, long ttlMillis) {
        result.put("ttlMs", ttlMillis);
        result.put("cacheScope", "private");
    }

    private static ObjectNode capabilities() {
        ObjectNode capabilities = NODES.objectNode();
        capabilities.putObject("tools");
        return capabilities;
    }

    private static ObjectNode serverInfo(String serverName) {
        String version = DirigibleConfig.PRODUCT_VERSION.getStringValue();
        return NODES.objectNode()
                    .put("name", serverName)
                    .put("version", version == null || version.isBlank() ? "unknown" : version);
    }

    private static McpAnswer result(JsonNode id, ObjectNode result) {
        ObjectNode body = envelope(id);
        body.set("result", result);
        return new McpAnswer(OK, body);
    }

    private static McpAnswer methodNotFound(JsonNode id) {
        return error(OK, id, McpProtocol.METHOD_NOT_FOUND, "Method not found");
    }

    private static McpAnswer unsupportedVersion(JsonNode id, String requested) {
        McpAnswer answer = error(BAD_REQUEST, id, McpProtocol.UNSUPPORTED_PROTOCOL_VERSION, "Unsupported protocol version");
        ObjectNode data = ((ObjectNode) answer.body()
                                              .get("error")).putObject("data");
        ArrayNode supported = data.putArray("supported");
        McpProtocol.SUPPORTED.forEach(supported::add);
        data.put("requested", requested);
        return answer;
    }

    private static McpAnswer headerMismatch(JsonNode id, String header, String headerValue, String bodyValue) {
        return error(BAD_REQUEST, id, McpProtocol.HEADER_MISMATCH,
                "Header mismatch: " + header + " header value '" + headerValue + "' does not match body value '" + bodyValue + "'");
    }

    private static McpAnswer error(int status, JsonNode id, int code, String message) {
        ObjectNode body = envelope(id);
        body.putObject("error")
            .put("code", code)
            .put("message", message);
        return new McpAnswer(status, body);
    }

    private static ObjectNode envelope(JsonNode id) {
        ObjectNode body = NODES.objectNode()
                               .put("jsonrpc", "2.0");
        body.set("id", id == null ? NODES.nullNode() : id);
        return body;
    }

    private static String text(JsonNode node) {
        return node != null && node.isString() ? node.asString() : null;
    }

    private static String header(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.startsWith(BASE64_PREFIX) && trimmed.endsWith(BASE64_SUFFIX)
                && trimmed.length() >= BASE64_PREFIX.length() + BASE64_SUFFIX.length()) {
            try {
                return new String(Base64.getDecoder()
                                        .decode(trimmed.substring(BASE64_PREFIX.length(), trimmed.length() - BASE64_SUFFIX.length())),
                        StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return trimmed;
            }
        }
        return trimmed;
    }

}
