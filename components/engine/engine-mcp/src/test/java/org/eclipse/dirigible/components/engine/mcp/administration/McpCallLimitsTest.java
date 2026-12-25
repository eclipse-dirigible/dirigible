/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.administration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** How many calls a person and a tenant may make in a minute, and how large a result may be. */
class McpCallLimitsTest {

    private static final String PER_PERSON = "DIRIGIBLE_MCP_CALLS_PER_PERSON_PER_MINUTE";

    private static final String PER_TENANT = "DIRIGIBLE_MCP_CALLS_PER_TENANT_PER_MINUTE";

    private static final String MAX_BYTES = "DIRIGIBLE_MCP_MAX_RESULT_BYTES";

    private Instant now = Instant.parse("2026-12-15T10:00:00Z");

    private final Clock clock = new Clock() {

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    };

    private final McpCallLimits limits = new McpCallLimits(clock);

    @BeforeEach
    void setUp() {
        Configuration.set(PER_PERSON, "2");
        Configuration.set(PER_TENANT, "3");
        Configuration.set(MAX_BYTES, "2048");
    }

    @AfterEach
    void tearDown() {
        Configuration.set(PER_PERSON, "60");
        Configuration.set(PER_TENANT, "600");
        Configuration.set(MAX_BYTES, "262144");
    }

    @Test
    void aPersonOverTheirLimitIsToldHowLongToWait() {
        assertTrue(limits.admit("acme", "ada")
                         .isEmpty());
        now = now.plusSeconds(20);
        assertTrue(limits.admit("acme", "ada")
                         .isEmpty());

        Optional<Refusal> refused = limits.admit("acme", "ada");

        assertEquals("application-core:refusals.mcp.personRateLimited", refused.orElseThrow()
                                                                               .getMessageKey());
        assertEquals(2, refused.get()
                               .getMessageParams()
                               .get("limit"));
        assertEquals(40L, refused.get()
                                 .getMessageParams()
                                 .get("seconds"));
    }

    @Test
    void theWindowSlidesSoAPersonMayCallAgainOnceTheOldestCallIsAMinuteOld() {
        limits.admit("acme", "ada");
        limits.admit("acme", "ada");
        now = now.plusSeconds(60);

        assertTrue(limits.admit("acme", "ada")
                         .isEmpty());
    }

    @Test
    void aRefusedCallIsNotCounted() {
        limits.admit("acme", "ada");
        limits.admit("acme", "ada");
        limits.admit("acme", "ada");
        limits.admit("acme", "ada");
        now = now.plusSeconds(60);

        assertTrue(limits.admit("acme", "ada")
                         .isEmpty());
        assertTrue(limits.admit("acme", "ada")
                         .isEmpty());
    }

    @Test
    void everybodyInATenantTogetherHasALimitOfTheirOwn() {
        limits.admit("acme", "ada");
        limits.admit("acme", "bob");
        limits.admit("acme", "eve");

        Optional<Refusal> refused = limits.admit("acme", "joe");

        assertEquals("application-core:refusals.mcp.tenantRateLimited", refused.orElseThrow()
                                                                               .getMessageKey());
        assertTrue(limits.admit("other", "joe")
                         .isEmpty(),
                "another tenant counts on its own");
    }

    @Test
    void theSamePersonInAnotherTenantCountsApart() {
        limits.admit("acme", "ada");
        limits.admit("acme", "ada");

        assertTrue(limits.admit("other", "ada")
                         .isEmpty());
    }

    @Test
    void aLimitOfZeroIsNoLimit() {
        Configuration.set(PER_PERSON, "0");
        Configuration.set(PER_TENANT, "0");

        for (int i = 0; i < 100; i++) {
            assertTrue(limits.admit("acme", "ada")
                             .isEmpty());
        }
    }

    @Test
    void aResultLargerThanAResultMayBeIsRefusedInKilobytes() {
        assertTrue(limits.refusalOfResult(2048)
                         .isEmpty());

        Refusal refused = limits.refusalOfResult(5000)
                                .orElseThrow();

        assertEquals("application-core:refusals.mcp.resultTooLarge", refused.getMessageKey());
        assertEquals(5L, refused.getMessageParams()
                                .get("size"));
        assertEquals(2L, refused.getMessageParams()
                                .get("limit"));
    }

    @Test
    void theCountsOfWhoeverStoppedCallingAreForgotten() {
        limits.admit("acme", "ada");
        limits.admit("acme", "ada");
        now = now.plusSeconds(61);
        limits.forgetIdle();

        assertTrue(limits.admit("acme", "ada")
                         .isEmpty());
    }

    @Test
    void oneRefusedCallOfAPersonAMinuteGoesOnTheRecord() {
        assertTrue(limits.recordsRefusal("acme", "ada"));
        assertFalse(limits.recordsRefusal("acme", "ada"));
        now = now.plusSeconds(59);
        assertFalse(limits.recordsRefusal("acme", "ada"));
        // another person's, and the same name in another tenant, are their own
        assertTrue(limits.recordsRefusal("acme", "bob"));
        assertTrue(limits.recordsRefusal("other", "ada"));

        now = now.plusSeconds(1);
        assertTrue(limits.recordsRefusal("acme", "ada"));
        assertFalse(limits.recordsRefusal("acme", "ada"));
    }

    @Test
    void oneRefusedConfirmationOfAProposalAMinuteGoesOnTheRecord() {
        assertTrue(limits.recordsRefusedConfirmation(7));
        assertFalse(limits.recordsRefusedConfirmation(7));
        assertTrue(limits.recordsRefusedConfirmation(8));

        now = now.plusSeconds(60);
        assertTrue(limits.recordsRefusedConfirmation(7));
    }

    @Test
    void aRecordedRefusalIsNotForgottenWithinItsMinute() {
        assertTrue(limits.recordsRefusal("acme", "ada"));
        now = now.plusSeconds(30);
        limits.forgetIdle();

        assertFalse(limits.recordsRefusal("acme", "ada"));
    }
}
