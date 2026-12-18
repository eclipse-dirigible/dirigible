/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.controller.schema;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Optional;
import org.eclipse.dirigible.engine.java.controller.ParamBinding;
import org.eclipse.dirigible.engine.java.controller.Route;
import org.eclipse.dirigible.sdk.platform.Documentation;
import tools.jackson.databind.node.ObjectNode;

/**
 * The schemas of one controller operation - a parameter, the request body, the result - read from
 * its declared Java types by {@link JsonSchemas}. The OpenAPI document of a controller and the tool
 * list of the Model Context Protocol endpoint both describe an operation by these, so the two never
 * disagree about what it takes and answers.
 */
public final class OperationSchemas {

    private OperationSchemas() {}

    /**
     * The schema of a path or query parameter, with the description its {@link Documentation} carries.
     * A missing query parameter is absent, not {@code null}, so its schema does not take {@code null}.
     *
     * @param route the operation
     * @param index the position of the parameter among the method's parameters
     * @return the schema of the parameter's value
     */
    public static ObjectNode parameter(Route route, int index) {
        Parameter parameter = route.method()
                                   .getParameters()[index];
        ObjectNode schema = JsonSchemas.ofParameter(parameter.getParameterizedType());
        Documentation documentation = parameter.getAnnotation(Documentation.class);
        if (documentation != null && !documentation.value()
                                                   .isBlank()) {
            schema.put("description", documentation.value());
        }
        return schema;
    }

    /**
     * The schema of the request body.
     *
     * @param route the operation
     * @return the schema, or empty for an operation that reads no body
     */
    public static Optional<ObjectNode> body(Route route) {
        for (ParamBinding binding : route.paramBindings()) {
            if (binding.kind() == ParamBinding.Kind.BODY) {
                return Optional.of(JsonSchemas.of(binding.genericType()));
            }
        }
        return Optional.empty();
    }

    /**
     * The schema of what the operation answers with a 200.
     *
     * @param method the method of the operation
     * @return the schema, or empty for an operation that writes its answer itself ({@code void}) or
     *         answers text ({@code String}), which the invoker writes as it is
     */
    public static Optional<ObjectNode> result(Method method) {
        if (method.getReturnType() == void.class || CharSequence.class.isAssignableFrom(method.getReturnType())) {
            return Optional.empty();
        }
        return Optional.of(JsonSchemas.of(method.getGenericReturnType()));
    }

    /**
     * Why a consumer cannot know the shape of what an operation answers.
     *
     * @param method the method of the operation
     * @return the reason, or empty for an operation whose result is typed or is text
     */
    public static Optional<String> untypedResult(Method method) {
        if (method.getReturnType() == void.class) {
            return Optional.of("the method returns void and writes its answer itself");
        }
        return result(method).filter(JsonSchemas::isOpen)
                             .map(schema -> "the method returns " + method.getGenericReturnType()
                                                                          .getTypeName()
                                     + ", which says nothing about the fields of its answer");
    }

}
