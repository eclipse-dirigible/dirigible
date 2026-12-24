/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.repository;

import java.math.BigDecimal;
import java.util.List;

/**
 * What a {@link GroupedQuery} answered (dirigible #9352).
 *
 * @param groups the groups, in the query's order
 * @param smallGroupsLeftOut whether at least one group was left out for having fewer rows than the
 *        query's minimum - how many, and what they held, is not told
 * @param more whether the query's limit cut the groups short
 */
public record Groups(List<Group> groups, boolean smallGroupsLeftOut, boolean more) {

    /**
     * One group of rows.
     *
     * @param keys the value of each key of the query, in its order: the name of the period for a date
     *        reduced to one, the property's value otherwise; {@code null} for the rows without a value
     * @param count the number of rows in the group
     * @param measures the value of each measure of the query, in its order; {@code null} where fewer
     *        rows of the group than the query's minimum have a value, so also where none has
     */
    public record Group(List<Object> keys, long count, List<BigDecimal> measures) {
    }
}
