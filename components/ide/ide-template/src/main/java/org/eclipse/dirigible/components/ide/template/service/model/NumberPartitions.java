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

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The Java the generated code draws a partitioned document number with (#9322): the partition value
 * built from the values of the relations the series is partitioned by, which is one relation for
 * {@code per: Company} and several for {@code per: [CashDesk, Kind]}.
 *
 * <p>
 * The relations arrive comma-joined, in the order of the intent's {@code per:}, because the model
 * and the {@code .glue} descriptors carry them as one string; the same helper serves the repository
 * and both issue stamps, so the three cannot read a partition differently.
 */
final class NumberPartitions {

    private static final String LIST_SEPARATOR = ",";

    private static final String DOCUMENT_NUMBERS = "org.eclipse.dirigible.sdk.numbering.DocumentNumbers";

    private NumberPartitions() {}

    /**
     * The expression yielding the partition value of an entity.
     *
     * @param entityVariable the Java variable holding the entity
     * @param per the partitioning properties, comma-joined
     * @param defaults the value each property falls back to when it is null (the relation's
     *        {@code init:}), comma-joined, an empty entry where a relation declares none; may be empty
     * @return the Java expression, or null when the series is not partitioned
     */
    static String expression(String entityVariable, String per, String defaults) {
        if (per == null || per.isBlank()) {
            return null;
        }
        List<String> properties = split(per);
        List<String> fallbacks = split(defaults == null ? "" : defaults);
        StringBuilder values = new StringBuilder();
        for (int i = 0; i < properties.size(); i++) {
            String read = entityVariable + "." + properties.get(i);
            String fallback = i < fallbacks.size() ? fallbacks.get(i) : "";
            values.append(i == 0 ? "" : ", ")
                  .append(fallback.isEmpty() ? read : "(" + read + " == null ? \"" + JavaLiterals.escape(fallback) + "\" : " + read + ")");
        }
        return DOCUMENT_NUMBERS + ".partition(" + values + ")";
    }

    /**
     * The Java string literals naming the partition columns, for the allocator call.
     *
     * @param columns the partition columns, comma-joined
     * @return {@code "A", "B"}, or null when there are none
     */
    static String columnLiterals(String columns) {
        if (columns == null || columns.isBlank()) {
            return null;
        }
        return split(columns).stream()
                             .map(column -> "\"" + JavaLiterals.escape(column) + "\"")
                             .collect(Collectors.joining(", "));
    }

    private static List<String> split(String joined) {
        return Arrays.asList(joined.split(LIST_SEPARATOR, -1));
    }
}
