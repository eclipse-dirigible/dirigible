/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.parser;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.intent.generator.MembersSupport;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.MembersIntent;
import org.eclipse.dirigible.components.intent.model.MembersWriteIntent;

/**
 * The structural rules of an identity entity's {@code members:} (#9180).
 *
 * <ul>
 * <li>It sits on the entity that declares {@code identity:}, whose field is the key: the platform
 * writes the member's lower-cased e-mail into it, so no {@code set:} names it - except
 * {@code forget:}, which must, because that value is the person's address.</li>
 * <li>{@code create:} lists {@code signIn} and/or {@code snapshot}; a record that is made needs a
 * unique identity field, so two first sign-ins at once can never both insert one.</li>
 * <li>A value is a literal of the field's type, {@code null}, a member fact ({@code {email}},
 * {@code {name}}, {@code {name|email}}) on a text field under {@code create}'s {@code set:}, or
 * {@code {erased}} on a text field under {@code forget:}. A removed member's record is written,
 * never deleted.</li>
 * </ul>
 */
final class MembersValidator {

    /** The {@code create:} signals. */
    private static final Set<String> SIGNALS = Set.of(MembersIntent.SIGN_IN, MembersIntent.SNAPSHOT);

    private MembersValidator() {}

    /**
     * Puts each {@code members:} {@code set:} map back from the raw tree, where its {@code null}s still
     * stand - the Gson round trip of the tree drops a {@code null} map value, which here is the erasure
     * of a field.
     *
     * @param tree the raw tree
     * @param model the typed model
     */
    static void restore(Object tree, IntentModel model) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("entities") instanceof List<?> entities)) {
            return;
        }
        for (int e = 0; e < entities.size() && e < model.getEntities()
                                                        .size(); e++) {
            MembersIntent typed = model.getEntities()
                                       .get(e)
                                       .getMembers();
            if (typed == null || !(entities.get(e) instanceof Map<?, ?> entity) || !(entity.get("members") instanceof Map<?, ?> members)) {
                continue;
            }
            if (members.get("set") instanceof Map<?, ?> set) {
                typed.setSet(copy(set));
            }
            restore(members.get("removed"), typed.getRemoved());
            restore(members.get("forget"), typed.getForget());
        }
    }

    private static void restore(Object raw, MembersWriteIntent typed) {
        if (typed != null && raw instanceof Map<?, ?> write && write.get("set") instanceof Map<?, ?> set) {
            typed.setSet(copy(set));
        }
    }

    private static Map<String, Object> copy(Map<?, ?> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        raw.forEach((key, value) -> copy.put(String.valueOf(key), value));
        return copy;
    }

    /**
     * Validates one entity's {@code members:}.
     *
     * @param entity the entity
     * @param issues the collecting issue list
     */
    static void validate(EntityIntent entity, List<String> issues) {
        MembersIntent members = entity.getMembers();
        if (members == null) {
            return;
        }
        String subject = "entity [" + entity.getName() + "] members";
        if (entity.getIdentity() == null || entity.getIdentity()
                                                  .isBlank()) {
            issues.add(subject + " needs identity: - the record made for a member is the one their login resolves to, keyed on that field");
            return;
        }
        FieldIntent identity = field(entity, entity.getIdentity());
        if (identity == null) {
            // validateIdentity has said so
            return;
        }
        Set<String> seen = new HashSet<>();
        for (String signal : members.getCreate()) {
            if (!SIGNALS.contains(signal)) {
                issues.add(subject + " create lists [" + signal + "] - the signals that make the record are signIn and snapshot");
            } else if (!seen.add(signal)) {
                issues.add(subject + " create lists [" + signal + "] twice");
            }
        }
        boolean creates = !members.getCreate()
                                  .isEmpty();
        if (!creates && !members.getSet()
                                .isEmpty()) {
            issues.add(subject + " set: says what a new record is made with, but create: lists no signal that makes one");
        }
        if (creates && !identity.isUnique()) {
            issues.add(subject + " makes a record per member, so its identity field [" + identity.getName()
                    + "] must declare unique: true - two first sign-ins at once would otherwise make two records");
        }
        if (!creates && members.getRemoved() == null && members.getForget() == null) {
            issues.add(subject + " declares nothing - list the signals in create:, or say what removed: or forget: writes");
        }
        validateSet(entity, identity, subject + " set", members.getSet(), Write.CREATE, issues);
        if (members.getRemoved() != null) {
            validateSet(entity, identity, subject + " removed set", members.getRemoved()
                                                                           .getSet(),
                    Write.REMOVED, issues);
        }
        if (members.getForget() != null) {
            Map<String, Object> forget = members.getForget()
                                                .getSet();
            if (!forget.containsKey(identity.getName())) {
                issues.add(subject + " forget set must name the identity field [" + identity.getName()
                        + "] - its value is the person's address, so null or \"{erased}\" blanks it");
            }
            validateSet(entity, identity, subject + " forget set", forget, Write.FORGET, issues);
        }
    }

    /** Which of the three writes a {@code set:} belongs to. */
    private enum Write {
        CREATE, REMOVED, FORGET
    }

    private static void validateSet(EntityIntent entity, FieldIntent identity, String subject, Map<String, Object> set, Write write,
            List<String> issues) {
        if (write != Write.CREATE && set.isEmpty()) {
            issues.add(subject + " names no field - say what is written, a removed member's record is never deleted");
        }
        for (Map.Entry<String, Object> member : set.entrySet()) {
            String name = member.getKey();
            String at = subject + " [" + name + "]";
            FieldIntent field = field(entity, name);
            if (field == null) {
                issues.add(at + " is not a field of [" + entity.getName() + "] - a relation takes its init: on a new record");
                continue;
            }
            if (field == identity && write != Write.FORGET) {
                issues.add(at + " is the identity field - the platform writes the member's lower-cased e-mail into it");
                continue;
            }
            if (field.isPrimaryKey()) {
                issues.add(at + " is the primary key, which is never written");
                continue;
            }
            if (!MembersSupport.writable(field)) {
                issues.add(at + " is a [" + field.getType()
                        + "] field - a member value is written to a string, text, number or boolean field");
                continue;
            }
            MembersSupport.Value value = MembersSupport.classify(member.getValue());
            switch (value.kind()) {
                case INVALID -> issues.add(at + " " + value.text());
                case NULL -> {
                    if (field.isRequired()) {
                        issues.add(at + " is null, but the field is required");
                    }
                }
                case FACT -> {
                    if (write != Write.CREATE) {
                        issues.add(at + " reads a member fact, which only a new record is made with - removed: and forget: write literals");
                    } else if (!MembersSupport.textual(field)) {
                        issues.add(at + " reads a member fact into a [" + field.getType() + "] field - facts are text");
                    }
                }
                case ERASED -> {
                    if (write != Write.FORGET) {
                        issues.add(at + " is {erased}, which only forget: writes");
                    } else if (!MembersSupport.textual(field)) {
                        issues.add(at + " is {erased} on a [" + field.getType() + "] field - it is text");
                    }
                }
                case LITERAL -> validateLiteral(at, field, value.text(), issues);
            }
        }
    }

    private static void validateLiteral(String at, FieldIntent field, String literal, List<String> issues) {
        switch (MembersSupport.type(field)) {
            case "boolean" -> {
                if (!"true".equalsIgnoreCase(literal) && !"false".equalsIgnoreCase(literal)) {
                    issues.add(at + " is [" + literal + "] on a boolean field - true or false");
                }
            }
            case "integer", "int", "long" -> {
                try {
                    Long.parseLong(literal.trim());
                } catch (NumberFormatException e) {
                    issues.add(at + " is [" + literal + "] on a whole-number field");
                }
            }
            case "decimal", "double" -> {
                try {
                    new java.math.BigDecimal(literal.trim());
                } catch (NumberFormatException e) {
                    issues.add(at + " is [" + literal + "] on a number field");
                }
            }
            default -> {
                // text takes any literal
            }
        }
    }

    private static FieldIntent field(EntityIntent entity, String name) {
        if (entity.getFields() == null) {
            return null;
        }
        for (FieldIntent field : entity.getFields()) {
            if (field.getName() != null && field.getName()
                                                .equals(name)) {
                return field;
            }
        }
        return null;
    }
}
