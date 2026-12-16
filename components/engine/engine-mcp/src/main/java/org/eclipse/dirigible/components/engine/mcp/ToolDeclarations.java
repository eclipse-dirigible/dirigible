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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.util.Optional;
import java.util.regex.Pattern;
import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.mcp.Tool;

/**
 * The one rule for which {@link Tool} declarations are offered. The catalogue lists by it and the
 * class consumer tells the developer by it, so a declaration that is not listed always has a reason
 * in the log.
 */
final class ToolDeclarations {

    /**
     * Letters, digits, underscore and hyphen, at most 64: the names every assistant accepts, which is
     * narrower than the protocol allows.
     */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private ToolDeclarations() {}

    /**
     * The name a declaration is called by.
     *
     * @param method a method carrying {@link Tool}
     * @return the declared name, or {@code <ClassName>_<methodName>} when none is declared
     */
    static String nameOf(Method method) {
        String declared = method.getAnnotation(Tool.class)
                                .name()
                                .trim();
        return declared.isEmpty() ? method.getDeclaringClass()
                                          .getSimpleName()
                + "_" + method.getName() : declared;
    }

    /**
     * Why a declaration is not offered.
     *
     * @param method a method carrying {@link Tool}
     * @return the reason, or empty for a declaration that is offered
     */
    static Optional<String> refusalOf(Method method) {
        if (!Modifier.isPublic(method.getModifiers())) {
            return Optional.of("the method is not public");
        }
        if (!method.isAnnotationPresent(Get.class)) {
            return Optional.of("only an operation that reads, a @Get method, is offered as a tool");
        }
        for (Parameter parameter : method.getParameters()) {
            if (parameter.isAnnotationPresent(Body.class)) {
                return Optional.of("the operation takes a @Body, and a tool passes path and query parameters only");
            }
        }
        if (method.getAnnotation(Tool.class)
                  .value()
                  .isBlank()) {
            return Optional.of("the description is blank, and an assistant chooses a tool by its description");
        }
        String name = nameOf(method);
        if (!NAME.matcher(name)
                 .matches()) {
            return Optional.of("the name [" + name + "] is not 1 to 64 characters of letters, digits, '_' and '-'");
        }
        return Optional.empty();
    }

}
