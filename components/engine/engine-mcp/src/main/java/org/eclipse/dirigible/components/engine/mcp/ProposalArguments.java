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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.eclipse.dirigible.engine.java.controller.Route;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The arguments of a tool that proposes, held to the schema the tool lists. A proposal is kept and
 * later written exactly as it was given, so it is refused here - when it is made, and again when it
 * is confirmed, against the schema of that moment - unless every argument is one the tool declares
 * and has the shape the tool declares for it. The binding of the confirmed call decides everything
 * finer, as for the same request made by hand.
 */
final class ProposalArguments {

    private static final String TYPE = "type";

    private static final String PROPERTIES = "properties";

    private ProposalArguments() {}

    /**
     * Why arguments are not ones the tool takes.
     *
     * @param schema the schema of the tool's arguments, as {@link ToolSchemas#inputOf} gives it
     * @param arguments the arguments, a JSON object
     * @return the reason, written for the assistant; empty for arguments the tool takes
     */
    static Optional<String> refusalOf(ObjectNode schema, JsonNode arguments) {
        JsonNode properties = schema.path(PROPERTIES);
        for (Map.Entry<String, JsonNode> argument : arguments.properties()) {
            JsonNode declared = properties.get(argument.getKey());
            if (declared == null) {
                return Optional.of("The argument [" + argument.getKey() + "] is not an argument of this tool.");
            }
            if (!conforms(declared, argument.getValue())) {
                return Optional.of("The argument [" + argument.getKey() + "] is not a value the tool takes for it: " + declared);
            }
        }
        for (JsonNode required : schema.path("required")) {
            if (!arguments.has(required.asString())) {
                return Optional.of("The argument [" + required.asString() + "] is required.");
            }
        }
        return Optional.empty();
    }

    /**
     * The values of the path's placeholders among the arguments.
     *
     * @param route the operation
     * @param arguments arguments {@link #refusalOf} accepted
     * @return the values by placeholder; a placeholder the arguments give no text, number or boolean
     *         for is absent
     */
    static Map<String, String> pathValues(Route route, JsonNode arguments) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String placeholder : route.placeholders()) {
            JsonNode value = arguments.get(placeholder);
            if (value != null && (value.isString() || value.isNumber() || value.isBoolean())) {
                values.put(placeholder, value.asString());
            }
        }
        return values;
    }

    /**
     * The body of the operation among the arguments: every argument that carries a value and is no
     * placeholder of the path. An argument given as {@code null} proposes nothing - an assistant sends
     * one for every member it leaves alone - so it is not sent to the operation and not shown to the
     * person: what the review shows is exactly what the operation receives.
     *
     * @param route the operation
     * @param arguments arguments {@link #refusalOf} accepted
     * @return the body, a JSON object
     */
    static ObjectNode body(Route route, JsonNode arguments) {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        for (Map.Entry<String, JsonNode> argument : arguments.properties()) {
            if (!argument.getValue()
                         .isNull()
                    && !route.placeholders()
                             .contains(argument.getKey())) {
                body.set(argument.getKey(), argument.getValue());
            }
        }
        return body;
    }

    /** Whether a value has the shape a schema built by {@code JsonSchemas} declares. */
    private static boolean conforms(JsonNode schema, JsonNode value) {
        JsonNode type = schema.get(TYPE);
        if (type == null) {
            return true;
        }
        if (value.isNull()) {
            return names(type, "null");
        }
        JsonNode constants = schema.get("enum");
        if (constants != null && !contains(constants, value)) {
            return false;
        }
        if (value.isString()) {
            JsonNode maxLength = schema.get("maxLength");
            return names(type, "string") && (maxLength == null || value.asString()
                                                                       .length() <= maxLength.asInt());
        }
        if (value.isBoolean()) {
            return names(type, "boolean");
        }
        if (value.isNumber()) {
            return names(type, "number") || names(type, "integer") && value.isIntegralNumber();
        }
        if (value.isArray()) {
            if (!names(type, "array")) {
                return false;
            }
            JsonNode items = schema.get("items");
            for (JsonNode element : value) {
                if (items != null && !conforms(items, element)) {
                    return false;
                }
            }
            return true;
        }
        return names(type, "object") && conformsAsObject(schema, value);
    }

    private static boolean conformsAsObject(JsonNode schema, JsonNode value) {
        JsonNode properties = schema.get(PROPERTIES);
        JsonNode values = schema.get("additionalProperties");
        for (Map.Entry<String, JsonNode> property : value.properties()) {
            JsonNode declared = properties == null ? null : properties.get(property.getKey());
            if (declared == null && properties != null) {
                return false;
            }
            JsonNode held = declared != null ? declared : values;
            if (held != null && held.isObject() && !conforms(held, property.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean names(JsonNode type, String name) {
        if (type.isArray()) {
            for (JsonNode one : type) {
                if (name.equals(one.asString())) {
                    return true;
                }
            }
            return false;
        }
        return name.equals(type.asString());
    }

    private static boolean contains(JsonNode constants, JsonNode value) {
        for (JsonNode constant : constants) {
            if (constant.equals(value)) {
                return true;
            }
        }
        return false;
    }
}
