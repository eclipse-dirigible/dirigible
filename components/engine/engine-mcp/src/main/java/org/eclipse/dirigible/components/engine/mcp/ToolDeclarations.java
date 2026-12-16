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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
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

    private static final int MAX_NAME_LENGTH = 64;

    /** What a project name may not carry into a tool name. */
    private static final Pattern NOT_IN_NAME = Pattern.compile("[^A-Za-z0-9_-]");

    /** Between the project and the tool in a name of the group. */
    private static final String GROUP_SEPARATOR = "__";

    /** The hexadecimal digits of the digest that ends a name of the group that was shortened. */
    private static final int DIGEST_LENGTH = 8;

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
     * The name a tool is offered by at the group's endpoint, where the tools of every project meet:
     * {@code <project>__<name>}, each character of the project's name that a tool name cannot carry
     * replaced by {@code _}. A name longer than 64 characters keeps its first 55 and ends with
     * {@code _} and eight hexadecimal digits of the SHA-256 of {@code <project>__<name>} as written, so
     * it stays within what assistants accept, keeps the project it starts with, and is the same on
     * every instance and every publish.
     *
     * @param project the project offering the tool
     * @param name the name the tool is offered by in its project, which {@link #refusalOf} accepted
     * @return the name in the group
     */
    static String groupNameOf(String project, String name) {
        String grouped = NOT_IN_NAME.matcher(project)
                                    .replaceAll("_")
                + GROUP_SEPARATOR + name;
        if (grouped.length() <= MAX_NAME_LENGTH) {
            return grouped;
        }
        String digest = HexFormat.of()
                                 .formatHex(sha256(project + GROUP_SEPARATOR + name))
                                 .substring(0, DIGEST_LENGTH);
        return grouped.substring(0, MAX_NAME_LENGTH - DIGEST_LENGTH - 1) + "_" + digest;
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256")
                                .digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime provides SHA-256", e);
        }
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
