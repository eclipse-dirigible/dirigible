/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * The subject a proposal about one record is reviewed under: it names the record a person knows.
 */
class ProposalReviewTest {

    @Test
    void aRecordIsNamedByItsLabelElseByItsId() {
        assertEquals("Order SO-1042, north", ProposalReview.ofRecord("Order", "SO-1042, north", 7)
                                                           .subject());
        assertEquals("Order 7", ProposalReview.ofRecord("Order", null, 7)
                                              .subject());
        assertEquals("Order 7", ProposalReview.ofRecord("Order", " ", 7)
                                              .subject());
        assertEquals("Invoice 7", ProposalReview.ofRecord("Invoice", "0f8fad5b-d9cb-469f-a165-70867728950e", 7)
                                                .subject(),
                "a document without its number yet");
    }

    @Test
    void aFieldIsNotNamedByTheNumberItsDocumentDoesNotHaveYet() {
        assertEquals(new ProposalReview.Field("Invoice", "Invoice", 9, "INV-9", null), ProposalReview.of("Payment 1")
                                                                                                     .with("Invoice", "Invoice", 9, "INV-9",
                                                                                                             "0f8fad5b-d9cb-469f-a165-70867728950e")
                                                                                                     .fields()
                                                                                                     .get(0));
    }
}
