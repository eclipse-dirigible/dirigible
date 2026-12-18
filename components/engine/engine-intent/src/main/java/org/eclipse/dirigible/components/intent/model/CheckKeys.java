/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The key a check's message is translated under, {@code checks.<Entity>_<key>} (#7611), and its
 * warning is confirmed by (#9126). An authored {@code id:} is the key. Without one the check is
 * keyed by what it is about (#9492) - {@code compare_Quantity_gt},
 * {@code requiredWhen_Customer_email} - so inserting, removing or reordering the entity's checks
 * does not hand one check's translation to another. A check whose kind names no subject, or whose
 * subject another check of the entity shares or an authored {@code id:} already takes, keeps the
 * positional key {@code <kind>_<index>}, the index counting all the entity's checks.
 *
 * <p>
 * One rule for the parser's {@code uses:} strip (which pins every check's key before it drops one)
 * and the generator, so both arrive at the same key.
 */
public final class CheckKeys {

    /**
     * What a check is, as far as its key is concerned.
     *
     * @param id the authored {@code id:}, or {@code null}
     * @param kind the check's kind
     * @param subject what the check is about ({@link #subject}), or {@code null} when its kind names
     *        none
     */
    public record Shape(String id, String kind, String subject) {
    }

    private CheckKeys() {}

    /**
     * What a check is about, as a key segment: the kind followed by the names that single it out.
     *
     * @param kind the check's kind
     * @param field {@code compare}, {@code itemsCompare}, {@code requiredWhen}: the field
     * @param op {@code compare}, {@code itemsCompare}: the operator
     * @param fields {@code exactlyOne}, {@code duplicate}: the fields
     * @param relations {@code agree}: the two relations
     * @param onProperty {@code agree}: the property the relations agree on
     * @param entity {@code exists}, {@code notExists}: the entity a row is looked up in
     * @param model {@code exists}, {@code notExists}: the model owning that entity, or {@code null}
     * @param over {@code itemsSumEqual}: the two item fields
     * @return the subject, or {@code null} for a kind that names none or a check missing its names
     */
    public static String subject(String kind, String field, String op, List<?> fields, List<?> relations, String onProperty, String entity,
            String model, List<?> over) {
        if (kind == null) {
            return null;
        }
        return switch (kind) {
            case "compare", "itemsCompare" -> join(kind, field, op);
            case "requiredWhen" -> join(kind, field);
            case "exactlyOne", "duplicate" -> join(kind, names(fields));
            case "agree" -> relations == null || relations.isEmpty() ? null : join(kind, names(relations), onProperty);
            case "exists", "notExists" -> model == null || model.isBlank() ? join(kind, entity) : join(kind, model, entity);
            case "itemsSumEqual" -> join(kind, names(over));
            default -> null;
        };
    }

    /**
     * The subject of a parsed check.
     *
     * @param check the check
     * @return the subject, or {@code null}
     */
    public static String subject(CheckIntent check) {
        return subject(check.getKind(), check.getField(), check.getOp(), check.getFields(), check.getRelations(), check.getOnProperty(),
                check.getEntity(), check.getModel(), check.getOver());
    }

    /**
     * The keys of one entity's checks, in declaration order, without the {@code <Entity>_} prefix.
     *
     * @param checks the entity's checks
     * @return each check's key
     */
    public static List<String> keys(List<Shape> checks) {
        Set<String> taken = new HashSet<>();
        Map<String, Integer> subjects = new HashMap<>();
        for (Shape check : checks) {
            if (isAuthored(check.id())) {
                taken.add(check.id()
                               .trim());
            } else if (check.subject() != null) {
                subjects.merge(check.subject(), 1, Integer::sum);
            }
        }
        List<String> keys = new ArrayList<>(checks.size());
        for (int index = 0; index < checks.size(); index++) {
            Shape check = checks.get(index);
            if (isAuthored(check.id())) {
                keys.add(check.id()
                              .trim());
            } else if (check.subject() != null && subjects.get(check.subject()) == 1 && !taken.contains(check.subject())) {
                keys.add(check.subject());
            } else {
                keys.add(check.kind() + "_" + index);
            }
        }
        return keys;
    }

    private static boolean isAuthored(String id) {
        return id != null && !id.isBlank();
    }

    private static String names(List<?> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        List<String> names = new ArrayList<>(values.size());
        for (Object value : values) {
            names.add(value == null ? null : value.toString());
        }
        return join(names.toArray(new String[0]));
    }

    /** The parts joined by {@code _}, each a key-safe segment; {@code null} when one is missing. */
    private static String join(String... parts) {
        StringBuilder key = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.isBlank()) {
                return null;
            }
            if (!key.isEmpty()) {
                key.append('_');
            }
            key.append(part.trim()
                           .replaceAll("[^A-Za-z0-9]+", "_"));
        }
        return key.toString();
    }
}
