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
import java.util.Map;

/**
 * The count of the rows a {@link Criteria} selects and the sum of some of their numeric properties,
 * computed by the database in one statement - what a roll-up reads instead of loading every row
 * (dirigible #9309).
 *
 * @param count the number of matching rows
 * @param sums the sum of each requested property; a property no matching row has a value for sums
 *        to zero
 */
public record Totals(long count, Map<String, BigDecimal> sums) {

    /**
     * @param property a property requested from {@link JavaRepository#totals(Criteria, java.util.List)}
     * @return its sum over the matching rows, zero when none has a value
     */
    public BigDecimal sum(String property) {
        BigDecimal sum = sums.get(property);
        if (sum == null) {
            throw new IllegalArgumentException("The sum of [" + property + "] was not requested");
        }
        return sum;
    }
}
