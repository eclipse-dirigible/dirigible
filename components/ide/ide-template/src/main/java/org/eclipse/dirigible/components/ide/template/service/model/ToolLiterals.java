/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.str;
import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.strOr;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.lang.model.SourceVersion;

/**
 * The Java spelling of a tool an application offers to assistants (the intent's {@code tools:},
 * #9351), shared by the entity and the report controllers that carry one.
 */
final class ToolLiterals {

    /** The parameter types a controller binds a query parameter to as they are. */
    private static final Set<String> ARGUMENT_CLASSES = Set.of("Integer", "Long", "Short", "Double", "Float", "Boolean");

    /** The property types an aggregate sums and averages. */
    private static final Set<String> SUMMED_CLASSES = Set.of("Short", "Integer", "Long", "Double", "Float", "java.math.BigDecimal");

    /** The names a record component may not have: the methods of {@code Object} it would hide. */
    private static final Set<String> NOT_A_COMPONENT =
            Set.of("clone", "finalize", "getClass", "hashCode", "notify", "notifyAll", "toString", "wait");

    private ToolLiterals() {}

    /**
     * Gives a tool entry its Java names and its texts as string literals: {@code javaName}
     * ({@code find_customers} is {@code FindCustomers}), {@code nameJava}, {@code descriptionJava} and,
     * for a tool with a title, {@code titleJava}.
     *
     * @param tool the tool entry of the model, with its {@code name} and {@code description}
     */
    static void name(Map<String, Object> tool) {
        String name = String.valueOf(tool.get("name"));
        StringBuilder javaName = new StringBuilder();
        for (String word : name.split("_")) {
            if (!word.isEmpty()) {
                javaName.append(Character.toUpperCase(word.charAt(0)))
                        .append(word, 1, word.length());
            }
        }
        tool.put("javaName", javaName.toString());
        tool.put("nameJava", JavaLiterals.escape(name));
        if (tool.get("title") != null) {
            tool.put("titleJava", JavaLiterals.escape(String.valueOf(tool.get("title"))));
        }
        tool.put("descriptionJava", JavaLiterals.escape(String.valueOf(tool.getOrDefault("description", ""))));
    }

    /**
     * The roles that may see a tool, as the elements of a {@code @Roles} array: the read roles of what
     * it reads and, since a writer may read, the write roles.
     *
     * @param roleRead the comma-separated read gate, or null
     * @param roleWrite the comma-separated write gate, or null
     * @return the quoted role names separated by commas, or null when nothing gates the read
     */
    static String roles(String roleRead, String roleWrite) {
        if (roleRead == null || roleRead.isBlank()) {
            return null;
        }
        return quoted(roleRead, roleWrite);
    }

    /**
     * The roles of comma-separated gates as the elements of a {@code @Roles} array, each once.
     *
     * @param roleRead the first gate
     * @param roleWrite the second gate, or null
     * @return the quoted role names separated by commas
     */
    static String quoted(String roleRead, String roleWrite) {
        Set<String> roles = new LinkedHashSet<>();
        for (String gate : new String[] {roleRead, roleWrite == null ? "" : roleWrite}) {
            for (String role : gate.split(",")) {
                if (!role.isBlank()) {
                    roles.add(role.trim());
                }
            }
        }
        return roles.stream()
                    .map(role -> "\"" + JavaLiterals.escape(role) + "\"")
                    .collect(Collectors.joining(", "));
    }

    /**
     * The name a report column has in the typed row a tool answers: the column's alias as a Java
     * identifier, told apart from the columns named before it.
     *
     * @param alias the column's alias
     * @param taken the names given so far, added to
     * @return the property name
     */
    static String property(String alias, Set<String> taken) {
        StringBuilder name = new StringBuilder();
        boolean upper = false;
        for (int index = 0; index < alias.length(); index++) {
            char character = alias.charAt(index);
            if (!Character.isJavaIdentifierPart(character)) {
                upper = true;
                continue;
            }
            name.append(upper ? Character.toUpperCase(character) : character);
            upper = false;
        }
        if (name.length() == 0 || !Character.isJavaIdentifierStart(name.charAt(0))) {
            name.insert(0, "Column");
        }
        if (SourceVersion.isKeyword(name) || NOT_A_COMPONENT.contains(name.toString())) {
            name.append("Value");
        }
        String base = name.toString();
        String unique = base;
        for (int suffix = 2; !taken.add(unique); suffix++) {
            unique = base + suffix;
        }
        return unique;
    }

    /**
     * The type a report column has in the typed row a tool answers. A report's rows are read as JSON
     * values, so a column is a whole number, a number, a truth value or text - a date is the text the
     * report answers it as.
     *
     * @param javaClass the Java type of the column's SQL type
     * @return the row property's Java type
     */
    static String rowClass(String javaClass) {
        return switch (javaClass) {
            case "Short", "Integer", "Long" -> "Long";
            case "java.math.BigDecimal", "Double", "Float" -> "java.math.BigDecimal";
            case "Boolean" -> "Boolean";
            default -> "String";
        };
    }

    /**
     * The type of the argument a tool compares a property with: the property's own where a controller
     * binds it, text otherwise (a date, a decimal), which the filter reads as the property's type.
     *
     * @param javaClass the property's Java type
     * @return the argument's Java type
     */
    /**
     * The type of an argument a tool proposes for an input a transition asks for, by the intent type of
     * the field: the JSON type its answer is posted in, which the transition converts itself.
     *
     * @param type the intent type of the prompted field, or {@code relation}
     * @return the argument's Java type
     */
    static String promptClass(String type) {
        return switch (type == null ? "" : type) {
            case "integer", "int", "relation" -> "Integer";
            case "long" -> "Long";
            case "decimal", "double" -> "java.math.BigDecimal";
            case "boolean" -> "Boolean";
            default -> "String";
        };
    }

    static String argumentClass(String javaClass) {
        return ARGUMENT_CLASSES.contains(javaClass) ? javaClass : "String";
    }

    /**
     * Whether an aggregate sums and averages a property of this type.
     *
     * @param javaClass the property's Java type
     * @return true for a number
     */
    static boolean isSummed(String javaClass) {
        return javaClass != null && SUMMED_CLASSES.contains(javaClass);
    }

    /**
     * Whether the date an aggregate groups or narrows by carries a time of day. A window over such a
     * property is compared by the day its periods are grouped by - the day of the value the database
     * stores - and not by an instant, so a window ends where a group does on every database.
     *
     * @param javaClass the date property's Java type
     * @param owner what names the property, for the failure
     * @return {@code true} for a timestamp, {@code false} for a date
     */
    static boolean isTimestamp(String javaClass, String owner) {
        if ("java.time.LocalDate".equals(javaClass)) {
            return false;
        }
        if ("java.time.Instant".equals(javaClass)) {
            return true;
        }
        throw new IllegalStateException(owner + ", a [" + javaClass + "] and not a date or a timestamp - regenerate the model");
    }

    /**
     * The roles any of which reads an entity - a writer may read -, or blank when nothing gates the
     * read.
     */
    static String readRoles(Map<String, Object> gate) {
        String roleRead = gate == null ? null : str(gate, "roleRead");
        if (roleRead == null || roleRead.isBlank()) {
            return "";
        }
        String roleWrite = strOr(gate, "roleWrite", "");
        return JavaLiterals.escape(roleWrite.isBlank() ? roleRead : roleRead + "," + roleWrite);
    }
}
