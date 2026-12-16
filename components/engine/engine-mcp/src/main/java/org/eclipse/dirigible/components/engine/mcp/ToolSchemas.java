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

import java.math.BigInteger;
import java.util.Set;
import org.eclipse.dirigible.engine.java.controller.ParamBinding;
import org.eclipse.dirigible.engine.java.controller.Route;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The JSON Schema of a tool's arguments, read from the operation's parameter bindings: a path
 * parameter is required, a query parameter optional.
 */
final class ToolSchemas {

    private static final Set<Class<?>> WHOLE_NUMBERS =
            Set.of(byte.class, Byte.class, short.class, Short.class, int.class, Integer.class, long.class, Long.class, BigInteger.class);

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
        for (ParamBinding binding : route.paramBindings()) {
            switch (binding.kind()) {
                case PATH -> {
                    properties.putObject(binding.name())
                              .put("type", typeOf(binding.targetType()));
                    required.add(binding.name());
                }
                case QUERY -> properties.putObject(binding.name())
                                        .put("type", typeOf(binding.targetType()));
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

    private static String typeOf(Class<?> type) {
        if (type == boolean.class || type == Boolean.class) {
            return "boolean";
        }
        if (WHOLE_NUMBERS.contains(type)) {
            return "integer";
        }
        if (type.isPrimitive() && type != char.class || Number.class.isAssignableFrom(type)) {
            return "number";
        }
        return "string";
    }

}
