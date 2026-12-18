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
import java.util.Optional;
import org.eclipse.dirigible.engine.java.controller.ParamBinding;
import org.eclipse.dirigible.engine.java.controller.Route;
import org.eclipse.dirigible.engine.java.controller.schema.OperationSchemas;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The JSON Schemas of a tool: its arguments, read from the operation's parameter bindings - a path
 * parameter is required, a query parameter optional, and for a tool that proposes the fields of the
 * body as the body declares them - and its result. Each value is described by
 * {@link OperationSchemas}, as the operation's OpenAPI document describes it (#9349).
 */
final class ToolSchemas {

    private ToolSchemas() {}

    /**
     * The schema of the arguments an operation takes.
     *
     * @param route the operation
     * @return the schema, an object whose properties are the operation's path and query parameters -
     *         for an operation whose call is kept as a proposal, its path parameters and the fields of
     *         its body
     */
    static ObjectNode inputOf(Route route) {
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        schema.put("type", "object");
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ArrayNode required = JsonNodeFactory.instance.arrayNode();
        // An operation that reads the request or the whole parameter map takes parameters it does not
        // declare, so its arguments stay open - unless its call is kept as a proposal, which carries
        // what the declaration names and nothing else: the fields of the body beside the path's.
        boolean proposes = ToolDeclarations.proposes(route);
        boolean closed = true;
        List<ParamBinding> bindings = route.paramBindings();
        for (int i = 0; i < bindings.size(); i++) {
            ParamBinding binding = bindings.get(i);
            switch (binding.kind()) {
                case PATH -> {
                    properties.set(binding.name(), OperationSchemas.parameter(route, i));
                    required.add(binding.name());
                }
                case QUERY -> properties.set(binding.name(), OperationSchemas.parameter(route, i));
                case CTX_REQUEST, CTX_PARAMS -> closed = closed && proposes;
                case BODY -> {
                    if (proposes) {
                        ObjectNode body = OperationSchemas.body(route)
                                                          .orElseThrow();
                        body.path("properties")
                            .properties()
                            .forEach(property -> properties.set(property.getKey(), property.getValue()));
                        // a field that may be empty may also be left out: a proposal carries what it changes
                        body.path("required")
                            .forEach(name -> {
                                if (!admitsNull(properties.path(name.asString()))) {
                                    required.add(name.asString());
                                }
                            });
                    }
                }
                default -> {
                    // the response is no argument
                }
            }
        }
        // a placeholder of the path the method does not bind is still a part of the address
        for (String placeholder : route.placeholders()) {
            if (!properties.has(placeholder)) {
                properties.putObject(placeholder)
                          .put("type", "string");
                required.add(placeholder);
            }
        }
        if (!properties.isEmpty()) {
            schema.set("properties", properties);
        }
        if (!required.isEmpty()) {
            schema.set("required", required);
        }
        if (closed) {
            schema.put("additionalProperties", false);
        }
        return schema;
    }

    /** Whether a property's schema takes {@code null} for a value. */
    private static boolean admitsNull(JsonNode property) {
        JsonNode type = property.path("type");
        if (type.isArray()) {
            for (JsonNode name : type) {
                if ("null".equals(name.asString())) {
                    return true;
                }
            }
            return false;
        }
        return "null".equals(type.asString(""));
    }

    /**
     * The schema of what a tool answers, in the form the client's revision accepts. The stateless
     * revision takes any schema; the earlier ones take an object only, so a list is described there by
     * its text alone. A result that says nothing about its shape has no schema in either.
     *
     * @param route the operation
     * @param modern whether the client speaks the stateless revision
     * @return the schema, or empty when the tool declares none to this client
     */
    static Optional<ObjectNode> outputOf(Route route, boolean modern) {
        if (ToolDeclarations.proposes(route)) {
            return Optional.of(proposal());
        }
        if (OperationSchemas.untypedResult(route.method())
                            .isPresent()) {
            return Optional.empty();
        }
        return OperationSchemas.result(route.method())
                               .filter(schema -> modern || isObject(schema));
    }

    /**
     * What every tool that proposes answers, whatever its operation answers once the proposal is
     * confirmed: that a proposal waits, where its person reviews it and until when.
     */
    private static ObjectNode proposal() {
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        properties.putObject("proposalId")
                  .put("type", "integer")
                  .put("description", "The proposal that now waits for the person.");
        properties.putObject("status")
                  .put("type", "string")
                  .put("description", "Always 'proposed': nothing was changed.");
        properties.putObject("expiresAt")
                  .put("type", "string")
                  .put("format", "date-time")
                  .put("description", "When the proposal is removed if the person has not confirmed it.");
        properties.putObject("reviewUrl")
                  .put("type", "string")
                  .put("description", "Where the person reviews and confirms the proposal, signed in to the application.");
        properties.putObject("message")
                  .put("type", "string")
                  .put("description", "What to tell the person.");
        ArrayNode required = schema.putArray("required");
        List.of("proposalId", "status", "expiresAt", "reviewUrl", "message")
            .forEach(required::add);
        return schema;
    }

    private static boolean isObject(JsonNode schema) {
        JsonNode type = schema.get("type");
        return type != null && type.isString() && "object".equals(type.asString());
    }

}
