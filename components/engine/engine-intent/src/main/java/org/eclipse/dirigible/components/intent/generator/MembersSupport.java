/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.MembersIntent;

/**
 * An identity entity's {@code members:} (#9180), read once for the parser and the glue generator:
 * what each value of its {@code set:} maps means, and the {@code members} glue entry the generated
 * {@code <Entity>Members} handler is rendered from.
 *
 * <p>
 * The glue entry carries data only - the field, its SQL type and the authored value or member fact
 * - and the Java a value becomes is decided where the handler is rendered, so the model never holds
 * a Java expression.
 */
public final class MembersSupport {

    /** The glue collection. */
    public static final String COLLECTION = "members";

    /** The member facts a value may read. */
    public static final Set<String> FACTS = Set.of("email", "name");

    /** The {@code forget:} placeholder unique to the record. */
    public static final String ERASED = "{erased}";

    /** A whole-value member fact, with fallbacks: {@code {name|email}}. */
    private static final Pattern FACT = Pattern.compile("^\\{\\s*([A-Za-z]+(?:\\s*\\|\\s*[A-Za-z]+)*)\\s*\\}$");

    /** The field types a member value may be written to. */
    private static final Set<String> WRITABLE_TYPES = Set.of("string", "text", "integer", "int", "long", "decimal", "double", "boolean");

    /** What one value of a {@code set:} map is. */
    public enum Kind {
        /** {@code null}: the field is emptied. */
        NULL,
        /** A literal the field takes as authored. */
        LITERAL,
        /** One or more member facts, the first with a value wins. */
        FACT,
        /** The {@code forget:} placeholder unique to the record. */
        ERASED,
        /** Anything else: a list, a map, a malformed or unknown token. */
        INVALID
    }

    /**
     * One classified value.
     *
     * @param kind what it is
     * @param text the literal as text, or the problem of an invalid value
     * @param facts the facts of a {@link Kind#FACT}, in the order they are tried
     */
    public record Value(Kind kind, String text, List<String> facts) {
    }

    private MembersSupport() {}

    /**
     * Classifies one authored value.
     *
     * @param raw the value as the YAML holds it
     * @return what it is
     */
    public static Value classify(Object raw) {
        if (raw == null) {
            return new Value(Kind.NULL, null, List.of());
        }
        if (raw instanceof Map<?, ?> || raw instanceof List<?>) {
            return new Value(Kind.INVALID, "is not a single value", List.of());
        }
        String text = String.valueOf(raw);
        if (raw instanceof String) {
            String trimmed = text.trim();
            if (ERASED.equals(trimmed.replace(" ", ""))) {
                return new Value(Kind.ERASED, null, List.of());
            }
            Matcher fact = FACT.matcher(trimmed);
            if (fact.matches()) {
                List<String> facts = new ArrayList<>();
                for (String name : fact.group(1)
                                       .split("\\|")) {
                    String fieldFact = name.trim();
                    if (!FACTS.contains(fieldFact)) {
                        return new Value(Kind.INVALID, "reads [" + fieldFact + "], which is not a member fact - one of email, name",
                                List.of());
                    }
                    facts.add(fieldFact);
                }
                return new Value(Kind.FACT, null, List.copyOf(facts));
            }
            if (text.indexOf('{') >= 0 || text.indexOf('}') >= 0) {
                return new Value(Kind.INVALID, "is not a member fact - a whole value {email}, {name} or {name|email}", List.of());
            }
        }
        return new Value(Kind.LITERAL, text, List.of());
    }

    /**
     * Whether a member value may be written to a field of this type at all.
     *
     * @param field the field
     * @return true for a string, text, integral, decimal or boolean field
     */
    public static boolean writable(FieldIntent field) {
        return WRITABLE_TYPES.contains(type(field));
    }

    /**
     * Whether the field holds text - the only kind a member fact or {@code {erased}} is written to.
     *
     * @param field the field
     * @return true for a string or text field
     */
    public static boolean textual(FieldIntent field) {
        String type = type(field);
        return "string".equals(type) || "text".equals(type);
    }

    /**
     * The authored type of a field, lower-cased, {@code string} when absent.
     *
     * @param field the field
     * @return the type
     */
    public static String type(FieldIntent field) {
        return field.getType() == null ? "string"
                : field.getType()
                       .trim()
                       .toLowerCase(Locale.ROOT);
    }

    /**
     * The generated handler's simple class name.
     *
     * @param entity the identity entity
     * @return {@code <Entity>Members}
     */
    public static String className(EntityIntent entity) {
        return entity.getName() + "Members";
    }

    /**
     * The {@code members} glue entries: one per entity declaring {@code members:} (the parser has
     * refused every invalid one).
     *
     * @param model the intent
     * @param settings the generation settings
     * @return the entries, in declaration order
     */
    public static List<Map<String, Object>> build(IntentModel model, IntentSettings settings) {
        List<Map<String, Object>> entries = new ArrayList<>();
        Map<String, String> compositionParents = IntentEntities.compositionParents(model);
        for (EntityIntent entity : model.getEntities()) {
            MembersIntent members = entity.getMembers();
            if (members == null || entity.getIdentity() == null || entity.getIdentity()
                                                                         .isBlank()) {
                continue;
            }
            String className = className(entity);
            if (!settings.shouldGenerate(COLLECTION, className)) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("className", className);
            entry.put("entity", entity.getName());
            entry.put("perspective", IntentEntities.resolvePerspective(entity.getName(), compositionParents, model));
            entry.put("keyProperty", IntentEntities.keyFieldName(entity));
            entry.put("identityProperty", IntentNaming.pascalCase(entity.getIdentity()));
            entry.put("createOnSignIn", Boolean.toString(members.createsOn(MembersIntent.SIGN_IN)));
            entry.put("createOnSnapshot", Boolean.toString(members.createsOn(MembersIntent.SNAPSHOT)));
            entry.put("create", assignments(entity, members.getSet()));
            entry.put("removed", assignments(entity, members.getRemoved() == null ? Map.of()
                    : members.getRemoved()
                             .getSet()));
            entry.put("forget", assignments(entity, members.getForget() == null ? Map.of()
                    : members.getForget()
                             .getSet()));
            entries.add(entry);
        }
        return entries;
    }

    /**
     * One descriptor per authored value, in the authored order: the field, its SQL type and the value.
     */
    private static List<Map<String, Object>> assignments(EntityIntent entity, Map<String, Object> set) {
        List<Map<String, Object>> assignments = new ArrayList<>();
        for (Map.Entry<String, Object> member : set.entrySet()) {
            FieldIntent field = field(entity, member.getKey());
            Value value = classify(member.getValue());
            Map<String, Object> assignment = new LinkedHashMap<>();
            assignment.put("field", IntentNaming.pascalCase(member.getKey()));
            assignment.put("dataType", IntentEntities.sqlType(field == null ? null : field.getType()));
            assignment.put("kind", value.kind()
                                        .name()
                                        .toLowerCase(Locale.ROOT));
            if (value.kind() == Kind.LITERAL) {
                assignment.put("value", value.text());
            } else if (value.kind() == Kind.FACT) {
                assignment.put("facts", value.facts());
            }
            assignments.add(assignment);
        }
        return assignments;
    }

    private static FieldIntent field(EntityIntent entity, String name) {
        for (FieldIntent field : entity.getFields()) {
            if (field.getName()
                     .equals(name)) {
                return field;
            }
        }
        return null;
    }
}
