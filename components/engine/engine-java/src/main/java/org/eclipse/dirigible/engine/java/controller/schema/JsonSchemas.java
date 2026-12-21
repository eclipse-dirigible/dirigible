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

import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.sdk.db.Column;
import org.eclipse.dirigible.sdk.db.CreatedAt;
import org.eclipse.dirigible.sdk.db.CreatedBy;
import org.eclipse.dirigible.sdk.db.GeneratedValue;
import org.eclipse.dirigible.sdk.db.Id;
import org.eclipse.dirigible.sdk.db.Lob;
import org.eclipse.dirigible.sdk.db.Transient;
import org.eclipse.dirigible.sdk.db.UpdatedAt;
import org.eclipse.dirigible.sdk.db.UpdatedBy;
import org.eclipse.dirigible.sdk.platform.Documentation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The JSON Schema (draft 2020-12) of a declared Java type, as a client Java controller writes and
 * reads it: the one description the OpenAPI document and the Model Context Protocol tool list both
 * show (#9349).
 *
 * <p>
 * The schema follows what the controller invoker's Jackson mapper does with the type, and nothing
 * is guessed: a record's components, an object's public fields and getters, the element of a
 * collection, the value of a map keyed by text, {@code java.time} in the wire format
 * {@link DirigibleConfig#JAVA_CONTROLLER_DATES_AS_TIMESTAMPS} selects, an enum's constant names. A
 * type that says nothing about its shape - {@link Object}, a {@code Map<String, Object>}, a JSON
 * tree - is an open schema, which {@link #isOpen(JsonNode)} recognises.
 *
 * <p>
 * A property's value may be {@code null} unless it is a primitive or an entity's {@link Id}: a
 * response withholds a role-scoped value by writing {@code null}, also in a column that is not
 * nullable. {@code required} names what a record must carry: every component of a record, an
 * entity's id and its columns declared {@code nullable = false}. A value the platform assigns - a
 * generated id, an audit column, a {@link Transient} field - is {@code readOnly}, so it is required
 * in a response only.
 */
public final class JsonSchemas {

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private static final String TYPE = "type";

    private static final String NULL = "null";

    /** The length a {@link Column} declares when it declares none. */
    private static final int DEFAULT_COLUMN_LENGTH = 255;

    private JsonSchemas() {}

    /**
     * The schema of a declared type.
     *
     * @param type the type, as declared on a method or a field, with its type arguments
     * @return the schema; empty (any value) for a type nothing is known of
     */
    public static ObjectNode of(Type type) {
        return of(type, new HashSet<>());
    }

    /**
     * The schema of a path or query parameter. A parameter's value is text whatever the body's date
     * format is, so a {@link LocalDate} parameter is always an ISO date ({@code YYYY-MM-DD}) - the one
     * form the controller invoker reads it in.
     *
     * @param type the parameter's declared type
     * @return the schema of its value
     */
    public static ObjectNode ofParameter(Type type) {
        return type == LocalDate.class ? typed("string").put("format", "date") : of(type);
    }

    /**
     * Whether a schema leaves the shape of its value open: it names no type, or it is an object with
     * neither properties nor a schema of its values, or an array of such values.
     *
     * @param schema a schema built by {@link #of(Type)}
     * @return {@code true} when a consumer learns nothing of the value's structure from the schema
     */
    public static boolean isOpen(JsonNode schema) {
        JsonNode type = schema.get(TYPE);
        if (type == null) {
            return !schema.has("enum");
        }
        if (has(type, "array")) {
            JsonNode items = schema.get("items");
            return items == null || isOpen(items);
        }
        if (has(type, "object")) {
            JsonNode values = schema.get("additionalProperties");
            return !schema.has("properties") && (values == null || !values.isObject() || isOpen(values));
        }
        return false;
    }

    private static ObjectNode of(Type type, Set<Class<?>> enclosing) {
        if (type instanceof ParameterizedType parameterized) {
            return ofParameterized(parameterized, enclosing);
        }
        if (type instanceof GenericArrayType array) {
            return arrayOf(of(array.getGenericComponentType(), enclosing));
        }
        if (type instanceof WildcardType wildcard) {
            return of(wildcard.getUpperBounds()[0], enclosing);
        }
        if (type instanceof TypeVariable<?> variable) {
            return of(variable.getBounds()[0], enclosing);
        }
        if (type instanceof Class<?> clazz) {
            return ofClass(clazz, enclosing);
        }
        return NODES.objectNode();
    }

    private static ObjectNode ofParameterized(ParameterizedType type, Set<Class<?>> enclosing) {
        Class<?> raw = (Class<?>) type.getRawType();
        Type[] arguments = type.getActualTypeArguments();
        if (Optional.class == raw) {
            return nullable(of(arguments[0], enclosing));
        }
        if (Iterable.class.isAssignableFrom(raw) && arguments.length == 1) {
            return arrayOf(of(arguments[0], enclosing));
        }
        if (Map.class.isAssignableFrom(raw) && arguments.length == 2) {
            ObjectNode schema = typed("object");
            ObjectNode values = of(arguments[1], enclosing);
            if (!values.isEmpty()) {
                schema.set("additionalProperties", values);
            }
            return schema;
        }
        return of(raw, enclosing);
    }

    private static ObjectNode ofClass(Class<?> type, Set<Class<?>> enclosing) {
        ObjectNode scalar = scalarOf(type);
        if (scalar != null) {
            return scalar;
        }
        if (type.isEnum()) {
            ObjectNode schema = typed("string");
            ArrayNode constants = schema.putArray("enum");
            for (Object constant : type.getEnumConstants()) {
                constants.add(((Enum<?>) constant).name());
            }
            return schema;
        }
        if (type.isArray()) {
            return arrayOf(of(type.getComponentType(), enclosing));
        }
        if (Iterable.class.isAssignableFrom(type)) {
            return arrayOf(NODES.objectNode());
        }
        if (Map.class.isAssignableFrom(type)) {
            return typed("object");
        }
        if (type == Object.class || JsonNode.class.isAssignableFrom(type) || type.getName()
                                                                                 .startsWith("com.google.gson.")) {
            return NODES.objectNode();
        }
        if (type.getName()
                .startsWith("java.") || type.isInterface() || !enclosing.add(type)) {
            // a platform type with no known wire form, an interface, or a type containing itself
            return typed("object");
        }
        try {
            return type.isRecord() ? ofRecord(type, enclosing) : ofBean(type, enclosing);
        } finally {
            enclosing.remove(type);
        }
    }

    private static ObjectNode scalarOf(Class<?> type) {
        if (type == String.class || type == CharSequence.class || type == char.class || type == Character.class) {
            return typed("string");
        }
        if (type == boolean.class || type == Boolean.class) {
            return typed("boolean");
        }
        if (type == int.class || type == Integer.class || type == short.class || type == Short.class || type == byte.class
                || type == Byte.class) {
            return typed("integer").put("format", "int32");
        }
        if (type == long.class || type == Long.class) {
            return typed("integer").put("format", "int64");
        }
        if (type == BigInteger.class) {
            return typed("integer");
        }
        if (type == float.class || type == Float.class) {
            return typed("number").put("format", "float");
        }
        if (type == double.class || type == Double.class) {
            return typed("number").put("format", "double");
        }
        if (type == BigDecimal.class) {
            return typed("number");
        }
        if (type == UUID.class) {
            return typed("string").put("format", "uuid");
        }
        if (type == byte[].class) {
            // Jackson writes bytes as Base64 text
            return typed("string").put("format", "byte");
        }
        return timeOf(type);
    }

    /** {@code java.time} and {@link Date} in the wire format the controller invoker writes them in. */
    private static ObjectNode timeOf(Class<?> type) {
        boolean timestamps = DirigibleConfig.JAVA_CONTROLLER_DATES_AS_TIMESTAMPS.getBooleanValue();
        if (type == Instant.class || type == OffsetDateTime.class || type == ZonedDateTime.class || Date.class.isAssignableFrom(type)) {
            return timestamps ? typed("number") : typed("string").put("format", "date-time");
        }
        if (type == LocalDate.class) {
            return timestamps ? arrayOf(typed("integer")) : typed("string").put("format", "date");
        }
        if (type == LocalDateTime.class || type == LocalTime.class) {
            // no offset, so neither RFC 3339 date-time nor time
            return timestamps ? arrayOf(typed("integer")) : typed("string");
        }
        if (type == Duration.class) {
            return timestamps ? typed("number") : typed("string").put("format", "duration");
        }
        return null;
    }

    private static ObjectNode ofRecord(Class<?> type, Set<Class<?>> enclosing) {
        ObjectNode schema = objectOf(type);
        ObjectNode properties = NODES.objectNode();
        ArrayNode required = NODES.arrayNode();
        for (RecordComponent component : type.getRecordComponents()) {
            ObjectNode property = of(component.getGenericType(), enclosing);
            if (!component.getType()
                          .isPrimitive()) {
                property = nullable(property);
            }
            describe(property, documentationOf(type, component.getName(), component.getAccessor()));
            properties.set(component.getName(), property);
            required.add(component.getName());
        }
        return withProperties(schema, properties, required);
    }

    private static ObjectNode ofBean(Class<?> type, Set<Class<?>> enclosing) {
        ObjectNode schema = objectOf(type);
        ObjectNode properties = NODES.objectNode();
        ArrayNode required = NODES.arrayNode();
        for (Field field : type.getFields()) {
            int modifiers = field.getModifiers();
            if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers)) {
                continue;
            }
            ObjectNode property = of(field.getGenericType(), enclosing);
            boolean id = field.isAnnotationPresent(Id.class);
            if (!field.getType()
                      .isPrimitive()
                    && !id) {
                property = nullable(property);
            }
            Column column = field.getAnnotation(Column.class);
            if (column != null && column.length() != DEFAULT_COLUMN_LENGTH && field.getType() == String.class
                    && !field.isAnnotationPresent(Lob.class)) {
                property.put("maxLength", column.length());
            }
            if (isAssigned(field)) {
                property.put("readOnly", true);
            }
            describe(property, field.getAnnotation(Documentation.class));
            properties.set(field.getName(), property);
            if (id || column != null && !column.nullable()) {
                required.add(field.getName());
            }
        }
        for (Method getter : type.getMethods()) {
            String name = propertyOf(getter);
            if (name == null || properties.has(name)) {
                continue;
            }
            ObjectNode property = of(getter.getGenericReturnType(), enclosing);
            if (!getter.getReturnType()
                       .isPrimitive()) {
                property = nullable(property);
            }
            describe(property, getter.getAnnotation(Documentation.class));
            properties.set(name, property);
        }
        return withProperties(schema, properties, required);
    }

    /** A value the platform assigns, which a caller never sends. */
    private static boolean isAssigned(Field field) {
        return field.isAnnotationPresent(GeneratedValue.class) || field.isAnnotationPresent(CreatedAt.class)
                || field.isAnnotationPresent(CreatedBy.class) || field.isAnnotationPresent(UpdatedAt.class)
                || field.isAnnotationPresent(UpdatedBy.class) || field.isAnnotationPresent(Transient.class);
    }

    /** The property a public getter stands for, as Jackson names it; {@code null} for no getter. */
    private static String propertyOf(Method method) {
        if (Modifier.isStatic(method.getModifiers()) || method.getParameterCount() > 0 || method.getDeclaringClass() == Object.class
                || method.getReturnType() == void.class) {
            return null;
        }
        String name = method.getName();
        if (name.startsWith("get") && name.length() > 3) {
            return decapitalize(name.substring(3));
        }
        if (name.startsWith("is") && name.length() > 2 && (method.getReturnType() == boolean.class)) {
            return decapitalize(name.substring(2));
        }
        return null;
    }

    private static String decapitalize(String name) {
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    private static Documentation documentationOf(Class<?> record, String component, Method accessor) {
        Documentation documentation = accessor.getAnnotation(Documentation.class);
        if (documentation != null) {
            return documentation;
        }
        try {
            return record.getDeclaredField(component)
                         .getAnnotation(Documentation.class);
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("The record " + record.getName() + " has no field of its component " + component, e);
        }
    }

    private static ObjectNode objectOf(Class<?> type) {
        ObjectNode schema = typed("object");
        describe(schema, type.getAnnotation(Documentation.class));
        return schema;
    }

    private static ObjectNode withProperties(ObjectNode schema, ObjectNode properties, ArrayNode required) {
        if (!properties.isEmpty()) {
            schema.set("properties", properties);
        }
        if (!required.isEmpty()) {
            schema.set("required", required);
        }
        return schema;
    }

    private static void describe(ObjectNode schema, Documentation documentation) {
        if (documentation != null && !documentation.value()
                                                   .isBlank()) {
            schema.put("description", documentation.value());
        }
    }

    /** The schema with {@code null} added to the values it accepts. */
    static ObjectNode nullable(ObjectNode schema) {
        JsonNode type = schema.get(TYPE);
        if (type == null || has(type, NULL)) {
            return schema;
        }
        ArrayNode types = NODES.arrayNode();
        if (type.isArray()) {
            type.forEach(types::add);
        } else {
            types.add(type.asString());
        }
        types.add(NULL);
        schema.set(TYPE, types);
        JsonNode constants = schema.get("enum");
        if (constants instanceof ArrayNode values) {
            values.addNull();
        }
        return schema;
    }

    private static boolean has(JsonNode type, String name) {
        if (type.isArray()) {
            for (JsonNode element : type) {
                if (name.equals(element.asString())) {
                    return true;
                }
            }
            return false;
        }
        return name.equals(type.asString());
    }

    private static ObjectNode arrayOf(ObjectNode items) {
        ObjectNode schema = typed("array");
        schema.set("items", items);
        return schema;
    }

    private static ObjectNode typed(String type) {
        return NODES.objectNode()
                    .put(TYPE, type);
    }

}
