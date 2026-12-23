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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * dirigible #9492: a check without an {@code id:} is keyed by what it is about, so inserting,
 * removing or reordering the entity's checks leaves its translation and its warning code where they
 * were; a check that names nothing, or whose subject is not its own, keeps its position.
 */
class CheckKeysTest {

    @Test
    void eachKindIsKeyedByWhatItIsAbout() {
        assertEquals("compare_quantity_gt", CheckKeys.subject("compare", "quantity", "gt", null, null, null, null, null, null));
        assertEquals("itemsCompare_price_gt", CheckKeys.subject("itemsCompare", "price", "gt", null, null, null, null, null, null));
        assertEquals("requiredWhen_Customer_email",
                CheckKeys.subject("requiredWhen", "Customer.email", null, null, null, null, null, null, null));
        assertEquals("exactlyOne_fromDate_note",
                CheckKeys.subject("exactlyOne", null, null, List.of("fromDate", "note"), null, null, null, null, null));
        assertEquals("duplicate_Vendor_vendorNumber",
                CheckKeys.subject("duplicate", null, null, List.of("Vendor", "vendorNumber"), null, null, null, null, null));
        assertEquals("agree_SalesInvoice_CustomerPayment_Customer",
                CheckKeys.subject("agree", null, null, null, List.of("SalesInvoice", "CustomerPayment"), "Customer", null, null, null));
        assertEquals("exists_Assignment", CheckKeys.subject("exists", null, null, null, null, null, "Assignment", null, null));
        assertEquals("notExists_projects_Assignment",
                CheckKeys.subject("notExists", null, null, null, null, null, "Assignment", "projects", null));
        assertEquals("itemsSumEqual_debit_credit",
                CheckKeys.subject("itemsSumEqual", null, null, null, null, null, null, null, List.of("debit", "credit")));
        assertNull(CheckKeys.subject("forbidWhen", null, null, null, null, null, null, null, null), "a condition alone names nothing");
        assertNull(CheckKeys.subject("compare", "quantity", null, null, null, null, null, null, null), "an incomplete check names nothing");
    }

    @Test
    void anInsertedCheckLeavesTheOthersKeysAlone() {
        CheckKeys.Shape quantity = shape(null, "compare", "compare_quantity_gt");
        CheckKeys.Shape discount = shape(null, "compare", "compare_discount_le");
        CheckKeys.Shape forbid = shape(null, "forbidWhen", null);
        assertEquals(List.of("compare_quantity_gt", "compare_discount_le", "forbidWhen_2"),
                CheckKeys.keys(List.of(quantity, discount, forbid)));
        assertEquals(List.of("compare_price_gt", "compare_quantity_gt", "compare_discount_le", "forbidWhen_3"),
                CheckKeys.keys(List.of(shape(null, "compare", "compare_price_gt"), quantity, discount, forbid)),
                "only a check that names nothing moves with its position");
    }

    @Test
    void aSharedSubjectFallsBackToThePositionAndAnIdWins() {
        CheckKeys.Shape soft = shape(null, "duplicate", "duplicate_vatNumber");
        CheckKeys.Shape gated = shape(null, "duplicate", "duplicate_vatNumber");
        assertEquals(List.of("duplicate_0", "duplicate_1"), CheckKeys.keys(List.of(soft, gated)), "neither is singled out");
        assertEquals(List.of("sameVat", "duplicate_vatNumber"),
                CheckKeys.keys(List.of(shape("sameVat", "duplicate", "duplicate_vatNumber"), gated)),
                "an id takes its check out of the comparison");
        assertEquals(List.of("compare_discount_le", "compare_1"), CheckKeys.keys(
                List.of(shape("compare_discount_le", "compare", "compare_quantity_gt"), shape(null, "compare", "compare_discount_le"))),
                "a subject an id already holds is not given to another check");
    }

    private static CheckKeys.Shape shape(String id, String kind, String subject) {
        return new CheckKeys.Shape(id, kind, subject);
    }
}
