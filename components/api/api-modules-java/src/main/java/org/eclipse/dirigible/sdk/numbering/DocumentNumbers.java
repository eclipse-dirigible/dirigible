/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.numbering;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

import org.eclipse.dirigible.components.engine.numbering.DocumentNumberService;
import org.eclipse.dirigible.components.engine.numbering.NumberedRows;
import org.eclipse.dirigible.sdk.component.Beans;

/**
 * Allocates gap-free document numbers from a named series.
 *
 * <p>
 * The number's SHAPE is not passed here and is deliberately not knowable from application code: a
 * series' prefix and total width are declared once in a module's {@code .numbers} artefact and are
 * configurable per tenant afterwards, so one application serves jurisdictions with different
 * numbering conventions without being forked or regenerated.
 *
 * <p>
 * A series may be PARTITIONED - typically per company, because two legal entities in one tenant
 * each owe their own sequential range. Pass the partition value (the {@code per} relation's id) and
 * that partition's own sequence is used.
 *
 * <p>
 * A series partitioned by SEVERAL relations ({@code per: [CashDesk, Kind]}) takes one partition
 * value built by {@link #partition(Object...)} from the relations' values, and may say where the
 * numbers already issued are stored so that a partition new to the series continues from the next
 * free number of its own rows - see {@link #next(String, String, String, String, String...)}.
 *
 * <p>
 * Drawn inside a unit of work ({@code UnitOfWork.call}), a number is part of it: a unit that rolls
 * back - the database refusing the very insert the number was drawn for - returns it, so the series
 * keeps no gap. Outside one, the allocation commits on its own and the number is spent whatever
 * happens next.
 *
 * <p>
 * Example: {@code DocumentNumbers.next("Sales Invoice", String.valueOf(entity.Company))}.
 */
public final class DocumentNumbers {

    private DocumentNumbers() {}

    /**
     * Allocate the next number of an unpartitioned series.
     *
     * @param series the series identity
     * @return the allocated number
     */
    public static String next(String series) {
        return next(series, null);
    }

    /**
     * Allocate the next number of a series within a partition.
     *
     * @param series the series identity
     * @param partition the partition value (the {@code per} relation's id), or null when the series is
     *        not partitioned
     * @return the allocated number
     */
    public static String next(String series, String partition) {
        try {
            return Beans.get(DocumentNumberService.class)
                        .next(series, partition);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to allocate a document number for series [" + series + "]", e);
        }
    }

    /**
     * The partition value of a series partitioned by one or several relations: the values of the
     * relations in the order of the intent's {@code per:}. A value that is not set counts as empty, and
     * all of them empty is no partition at all - the series' base row, as for a single relation.
     *
     * @param values the relations' values, in the order of {@code per:}
     * @return the partition value, or null when no component is set
     */
    public static String partition(Object... values) {
        List<String> components = Arrays.stream(values)
                                        .map(value -> value == null ? "" : String.valueOf(value))
                                        .toList();
        return components.stream()
                         .allMatch(String::isEmpty) ? null : String.join(DocumentNumberService.PARTITION_SEPARATOR, components);
    }

    /**
     * Allocate the next number of a series within a partition whose numbers may be stored already.
     *
     * <p>
     * A partition has its row in the numbering table from its first allocation. When the series was
     * partitioned differently before - {@code per: CashDesk} became {@code per: [CashDesk, Kind]} -
     * that first allocation continues from the highest number already stored for the partition in the
     * numbered entity's table, so issued records keep their numbers and none is issued twice.
     *
     * @param series the series identity
     * @param partition the partition value, from {@link #partition(Object...)}
     * @param table the numbered entity's table
     * @param numberColumn the column holding the number
     * @param partitionColumns the columns of the partitioning relations, in the order of the partition
     *        value's components
     * @return the allocated number
     */
    public static String next(String series, String partition, String table, String numberColumn, String... partitionColumns) {
        try {
            return Beans.get(DocumentNumberService.class)
                        .next(series, partition, new NumberedRows(table, numberColumn, List.of(partitionColumns)));
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to allocate a document number for series [" + series + "]", e);
        }
    }
}
