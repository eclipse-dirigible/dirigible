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
 * parameter is required, a query parameter optional - and its result. Each value is described by
 * {@link OperationSchemas}, as the operation's OpenAPI document describes it (#9349).
 */
final class ToolSchemas {

    private ToolSchemas() {}

    /**
     * The schema of the arguments an operation takes.
     *
     * @param route the operation
     * @return the schema, an object whose properties are the operation's path and query parameters
     */
    static ObjectNode inputOf(Route route) {
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        schema.put("type", "object");
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ArrayNode required = JsonNodeFactory.instance.arrayNode();
        // An operation that reads the request or the whole parameter map takes parameters it does not
        // declare, so its arguments stay open.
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
                case CTX_REQUEST, CTX_PARAMS -> closed = false;
                default -> {
                    // the response and a body are no arguments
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
        if (OperationSchemas.untypedResult(route.method())
                            .isPresent()) {
            return Optional.empty();
        }
        return OperationSchemas.result(route.method())
                               .filter(schema -> modern || isObject(schema));
    }

    private static boolean isObject(JsonNode schema) {
        JsonNode type = schema.get("type");
        return type != null && type.isString() && "object".equals(type.asString());
    }

}
