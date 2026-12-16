/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * A contribution implements {@code refusal} (generated before dirigible #9359) or {@code refuse}
 * (generated since), and the other one answers through it, so the target's repository asks
 * {@code refuse} of both.
 */
class TargetAgreementRuleTest {

    @Test
    void aContributionGeneratedBeforeIsRefusedWithItsMessage() {
        TargetAgreementRule rule = new TargetAgreementRule() {
            @Override
            public Set<String> agreedProperties(String targetEntity) {
                return Set.of("Customer");
            }

            @Override
            public String refusal(String targetEntity, Object targetId, String property) {
                return "Customer".equals(property) ? "This payment belongs to a different customer" : null;
            }
        };

        assertEquals("This payment belongs to a different customer", rule.refuse("Payment", 1, "Customer")
                                                                         .getMessage());
        assertNull(rule.refuse("Payment", 1, "Amount"));
    }

    @Test
    void aContributionGeneratedSinceIsReadThroughRefusalToo() {
        TargetAgreementRule rule = new TargetAgreementRule() {
            @Override
            public Set<String> agreedProperties(String targetEntity) {
                return Set.of("Customer");
            }

            @Override
            public ValidationException refuse(String targetEntity, Object targetId, String property) {
                return "Customer".equals(property)
                        ? new ValidationException("This payment belongs to a different customer", "billing:checks.agree", Map.of(),
                                property)
                        : null;
            }
        };

        assertEquals("Customer", rule.refuse("Payment", 1, "Customer")
                                     .getField());
        assertEquals("This payment belongs to a different customer", rule.refusal("Payment", 1, "Customer"));
        assertNull(rule.refusal("Payment", 1, "Amount"));
    }
}
