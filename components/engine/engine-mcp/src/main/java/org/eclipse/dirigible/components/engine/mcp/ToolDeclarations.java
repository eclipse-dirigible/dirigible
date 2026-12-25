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
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.eclipse.dirigible.engine.java.controller.Route;
import org.eclipse.dirigible.engine.java.controller.schema.JsonSchemas;
import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.Post;
import org.eclipse.dirigible.sdk.http.Put;
import org.eclipse.dirigible.sdk.http.QueryParam;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The one rule for which {@link Tool} declarations are offered, and for which of them propose
 * instead of answering: an operation that reads is called, an operation that writes a record is
 * never called by a tool - its call is kept as a proposal a person confirms in the application -
 * and an operation that deletes is not offered at all. The catalogue lists by it and the class
 * consumer tells the developer by it, so a declaration that is not listed always has a reason in
 * the log.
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

    /** A placeholder of an operation's path. */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\w+)\\}");

    /** Where a name breaks into words: at {@code _} and {@code -}, and at the humps of a Java name. */
    private static final Pattern WORD_BREAK = Pattern.compile("[_-]+|(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");

    /** An abbreviation, which keeps its capitals in a title. */
    private static final Pattern ABBREVIATION = Pattern.compile("[A-Z0-9]{2,}");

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

    /**
     * What a person reads for a tool where their assistant lists it or asks to use it.
     *
     * @param method a method carrying {@link Tool}
     * @return the declared title, or the tool's name as words when none is declared:
     *         {@code find_customers} is {@code Find customers}
     */
    static String titleOf(Method method) {
        String declared = method.getAnnotation(Tool.class)
                                .title()
                                .trim();
        return declared.isEmpty() ? asWords(nameOf(method)) : declared;
    }

    /**
     * The title a tool has at the group's endpoint, where two applications may offer tools of one
     * title.
     *
     * @param project the project offering the tool
     * @param title the title the tool has in its project
     * @return the title followed by the project's name
     */
    static String groupTitleOf(String project, String title) {
        return title + " (" + project + ")";
    }

    private static String asWords(String name) {
        String words = Stream.of(WORD_BREAK.split(name))
                             .filter(word -> !word.isEmpty())
                             .map(word -> ABBREVIATION.matcher(word)
                                                      .matches() ? word : word.toLowerCase(Locale.ROOT))
                             .collect(Collectors.joining(" "));
        return words.isEmpty() ? name : Character.toUpperCase(words.charAt(0)) + words.substring(1);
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
        boolean reads = method.isAnnotationPresent(Get.class);
        if (!reads && !method.isAnnotationPresent(Post.class) && !method.isAnnotationPresent(Put.class)) {
            return Optional.of("only an operation that reads, a @Get method, or one that writes a record, a @Post or @Put method"
                    + " whose call becomes a proposal, is offered as a tool");
        }
        Optional<String> refusal = reads ? readingRefusalOf(method) : proposingRefusalOf(method);
        if (refusal.isPresent()) {
            return refusal;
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

    /**
     * Whether a call of an offered operation is kept as a proposal instead of made: every operation
     * that does not read. The verb decides, and nothing in a declaration turns a proposal into a write.
     *
     * @param route an operation {@link #refusalOf} accepted
     * @return {@code true} for an operation that writes
     */
    static boolean proposes(Route route) {
        return route.httpMethod() != HttpMethod.GET;
    }

    private static Optional<String> readingRefusalOf(Method method) {
        for (Parameter parameter : method.getParameters()) {
            if (parameter.isAnnotationPresent(Body.class)) {
                return Optional.of("the operation takes a @Body, and a tool that reads passes path and query parameters only");
            }
        }
        return Optional.empty();
    }

    /**
     * Why an operation that writes cannot be proposed: its proposal is the path parameters and the
     * fields of its body, kept and shown to a person exactly as they will be written, so both must be
     * known by name.
     */
    private static Optional<String> proposingRefusalOf(Method method) {
        Set<String> pathNames = new HashSet<>();
        Post post = method.getAnnotation(Post.class);
        Matcher placeholder = PLACEHOLDER.matcher(post != null ? post.value()
                : method.getAnnotation(Put.class)
                        .value());
        while (placeholder.find()) {
            pathNames.add(placeholder.group(1));
        }
        Parameter body = null;
        for (Parameter parameter : method.getParameters()) {
            if (parameter.isAnnotationPresent(QueryParam.class)) {
                return Optional.of("the operation takes a @QueryParam, and a tool that proposes passes path parameters and the fields"
                        + " of its @Body only");
            }
            if (parameter.isAnnotationPresent(Body.class)) {
                if (body != null) {
                    return Optional.of("the operation takes more than one @Body");
                }
                body = parameter;
            }
        }
        if (body == null) {
            return Optional.empty();
        }
        ObjectNode schema = JsonSchemas.of(body.getParameterizedType());
        JsonNode properties = schema.get("properties");
        if (properties == null || properties.isEmpty() || schema.has("additionalProperties")) {
            return Optional.of("the @Body declares no fields - a record or a class with public fields - and a proposal shows a person"
                    + " each field it would write");
        }
        for (String name : properties.propertyNames()) {
            if (pathNames.contains(name)) {
                return Optional.of("the @Body and the path both declare [" + name + "], and each is an argument of the tool");
            }
        }
        return Optional.empty();
    }

}
