/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.users;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Why a change was not applied is translated by the server for a code the platform knows, and left
 * as the provisioning system wrote it otherwise (#8856).
 */
class TenantUserOutcomesTest {

    private static final Optional<String> BG = Optional.of("bg");

    private RefusalMessages messages;
    private TenantUserOutcomes outcomes;

    @BeforeEach
    void setUp() {
        messages = mock(RefusalMessages.class);
        outcomes = new TenantUserOutcomes(messages);
    }

    @Test
    void aKnownCodeIsTranslatedWithItsKey() {
        when(messages.message(argThat(refusal -> refusal.getMessageKey()
                                                        .equals("application-core:refusals.tenantUsers.outcome.LAST_OWNER")
                && refusal.getText()
                          .equals("The tenant would be left without an owner.")),
                eq(BG))).thenReturn("Наемателят ще остане без собственик.");

        TenantUserView.Outcome outcome = outcomes.translated(user("LAST_OWNER", "the tenant would have no owner"), BG)
                                                 .lastError();

        assertEquals("LAST_OWNER", outcome.code());
        assertEquals("Наемателят ще остане без собственик.", outcome.message());
        assertEquals("application-core:refusals.tenantUsers.outcome.LAST_OWNER", outcome.messageKey());
    }

    @Test
    void anUnknownCodeKeepsTheProvisioningSystemsMessage() {
        TenantUserView user = user("QUOTA_EXCEEDED", "the identity provider's quota is exceeded");

        TenantUserView translated = outcomes.translated(user, BG);

        assertSame(user, translated);
        assertNull(translated.lastError()
                             .messageKey());
        verifyNoInteractions(messages);
    }

    @Test
    void aFailureNamesTheProvisioningSystemsDetailInsideItsTranslatedSentence() {
        when(messages.message(argThat(refusal -> refusal.getMessageKey()
                                                        .equals("application-core:refusals.tenantUsers.outcome.FAILED_DETAIL")
                && "the identity provider was down".equals(refusal.getMessageParams()
                                                                  .get("detail"))),
                eq(BG))).thenReturn("Промяната не можа да бъде изпълнена: the identity provider was down");

        TenantUserView.Outcome detailed = outcomes.translated(user(TenantUserOutcomes.FAILED, "the identity provider was down"), BG)
                                                  .lastError();

        assertEquals("Промяната не можа да бъде изпълнена: the identity provider was down", detailed.message());
        assertEquals("application-core:refusals.tenantUsers.outcome.FAILED_DETAIL", detailed.messageKey());
    }

    @Test
    void aFailureWithoutADetailIsTranslated() {
        when(messages.message(any(), eq(BG))).thenReturn("Промяната не можа да бъде изпълнена.");

        TenantUserView.Outcome bare = outcomes.translated(user(TenantUserOutcomes.FAILED, null), BG)
                                              .lastError();

        assertEquals("Промяната не можа да бъде изпълнена.", bare.message());
        assertEquals("application-core:refusals.tenantUsers.outcome.FAILED", bare.messageKey());
    }

    @Test
    void aUserWithoutAnOutcomeIsUnchanged() {
        TenantUserView user = new TenantUserView(1L, "ann@example.com", "ASSIGNED", 1, List.of(), null, null, null, null, null, null);

        assertSame(user, outcomes.translated(user, BG));
        verifyNoInteractions(messages);
    }

    private static TenantUserView user(String code, String message) {
        return new TenantUserView(1L, "ann@example.com", "ASSIGNED", 1, List.of(), null, null, null, null,
                new TenantUserView.Outcome(code, message, null), null);
    }
}
