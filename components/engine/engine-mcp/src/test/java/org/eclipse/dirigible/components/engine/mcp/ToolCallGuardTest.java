/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCall;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallLimits;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallRecord;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCaller;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposals;
import org.eclipse.dirigible.engine.java.controller.ControllerEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * What stands between an assistant and the tools of a tenant: the switch, the limits and the
 * record.
 */
class ToolCallGuardTest {

    private final McpTenantAccessService access = mock(McpTenantAccessService.class);

    private final McpCallLimits limits = mock(McpCallLimits.class);

    private final McpCallRecord record = mock(McpCallRecord.class);

    private final McpProposals proposals = mock(McpProposals.class);

    private final RefusalMessages messages = mock(RefusalMessages.class);

    private final TenantContext tenantContext = mock(TenantContext.class);

    private final ToolDefinition tool = new ToolDefinition("listOrders", "List orders", "Lists the orders",
            new ControllerEntry("shop", "shop.Orders", "/services/java/shop/Orders", null, List.of()), null);

    private ToolCallGuard guard;

    @BeforeEach
    void setUp() {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn("acme");
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        when(messages.message(any(), any())).thenAnswer(invocation -> invocation.<Refusal>getArgument(0)
                                                                                .getText());
        when(limits.admit(any(), any())).thenReturn(Optional.empty());
        when(limits.refusalOfResult(org.mockito.ArgumentMatchers.anyLong())).thenReturn(Optional.empty());
        SecurityContextHolder.getContext()
                             .setAuthentication(new UsernamePasswordAuthenticationToken("ada", null,
                                     List.of(new SimpleGrantedAuthority("ROLE_Sales"))));
        guard = new ToolCallGuard(access, limits, record, proposals, messages, tenantContext,
                Clock.fixed(Instant.parse("2026-12-15T10:00:00Z"), ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aTenantWithAccessOffHasNoEndpoint() {
        when(access.admission(eq("acme"), any(org.springframework.security.core.Authentication.class))).thenReturn(
                McpTenantAccessService.Admission.OFF);

        McpAnswer answer = guard.refusal(request("/services/mcp/shop"))
                                .orElseThrow();

        assertEquals(404, answer.status());
        assertNull(answer.body());
    }

    @Test
    void aCallerWithoutTheRolesIsToldWhy() {
        when(access.admission(eq("acme"), any(org.springframework.security.core.Authentication.class))).thenReturn(
                McpTenantAccessService.Admission.ROLE);

        McpAnswer answer = guard.refusal(request("/services/mcp"))
                                .orElseThrow();

        assertEquals(403, answer.status());
        assertEquals(-32001, answer.body()
                                   .get("error")
                                   .get("code")
                                   .asInt());
        assertTrue(answer.body()
                         .get("error")
                         .get("message")
                         .asString()
                         .startsWith("Assistants may be used in this tenant only by people holding"));
    }

    @Test
    void anAdmittedCallerIsLetThrough() {
        when(access.admission(eq("acme"), any(org.springframework.security.core.Authentication.class))).thenReturn(
                McpTenantAccessService.Admission.ADMITTED);

        assertTrue(guard.refusal(request("/services/mcp/shop"))
                        .isEmpty());
    }

    @Test
    void nobodySignedInMeansNoEndpoint() {
        SecurityContextHolder.clearContext();

        assertEquals(404, guard.refusal(request("/services/mcp/shop"))
                               .orElseThrow()
                               .status());
    }

    @Test
    void anAnsweredCallIsRecordedWithItsSize() {
        ToolResult result = new ToolResult("[{\"id\":1}]", false);

        assertSame(result, guard.call(tool, request("/services/mcp/shop"), () -> result));

        McpCallRecord.Call call = recorded();
        assertEquals(McpCall.Outcome.OK, call.outcome());
        assertEquals("shop", call.application());
        assertEquals("listOrders", call.tool());
        assertEquals(10, call.resultBytes());
        assertFalse(call.groupEndpoint());
    }

    @Test
    void aCallToTheEndpointOfEveryApplicationIsRecordedAsSuch() {
        guard.call(tool, request("/services/mcp"), () -> new ToolResult("{}", true));

        McpCallRecord.Call call = recorded();
        assertTrue(call.groupEndpoint());
        assertEquals(McpCall.Outcome.ERROR, call.outcome());
    }

    @Test
    void aCallOverTheRateLimitIsNotMadeButRecorded() {
        when(limits.admit("acme", "ada")).thenReturn(Optional.of(Refusal.conflict("application-core:refusals.mcp.personRateLimited",
                "Too many tool calls: at most {limit} a minute are allowed for one person. Try again in {seconds} s.", "limit", 60,
                "seconds", 5L)));
        when(limits.recordsRefusal("acme", "ada")).thenReturn(true);

        ToolResult result = guard.call(tool, request("/services/mcp/shop"), () -> {
            throw new AssertionError("the call must not be made");
        });

        assertTrue(result.error());
        assertTrue(result.text()
                         .startsWith("Too many tool calls"));
        assertEquals(McpCall.Outcome.RATE_LIMITED, recorded().outcome());
    }

    @Test
    void aResultLargerThanAResultMayBeIsWithheld() {
        when(limits.refusalOfResult(10)).thenReturn(Optional.of(Refusal.conflict("application-core:refusals.mcp.resultTooLarge",
                "The result of this tool is {size} KB, more than the {limit} KB a result may carry. Ask for less, for example a smaller page or a narrower filter.",
                "size", 1L, "limit", 1L)));

        ToolResult result = guard.call(tool, request("/services/mcp/shop"), () -> new ToolResult("[{\"id\":1}]", false));

        assertTrue(result.error());
        assertFalse(result.text()
                          .contains("\"id\""));
        McpCallRecord.Call call = recorded();
        assertEquals(McpCall.Outcome.TOO_LARGE, call.outcome());
        assertEquals(10, call.resultBytes());
    }

    @Test
    void aCallThatCannotBeRecordedHasItsResultWithheld() {
        doThrow(new IllegalStateException("the database is gone")).when(record)
                                                                  .record(any(), any(), any());

        ToolResult result = guard.call(tool, request("/services/mcp/shop"), () -> new ToolResult("secret", false));

        assertTrue(result.error());
        assertEquals("The call could not be recorded, so its result is withheld. Try again later.", result.text());
    }

    @Test
    void theCallsRefusedOverTheRateLimitDoNotGrowTheRecord() {
        when(limits.admit("acme", "ada")).thenReturn(Optional.of(Refusal.conflict("application-core:refusals.mcp.personRateLimited",
                "Too many tool calls: at most {limit} a minute are allowed for one person. Try again in {seconds} s.", "limit", 60,
                "seconds", 5L)));
        when(limits.recordsRefusal("acme", "ada")).thenReturn(true, false, false);

        for (int i = 0; i < 3; i++) {
            assertTrue(guard.call(tool, request("/services/mcp/shop"), () -> {
                throw new AssertionError("the call must not be made");
            })
                            .error());
        }

        assertEquals(McpCall.Outcome.RATE_LIMITED, recorded().outcome());
    }

    @Test
    void aCallNamingNoToolIsCountedAgainstTheRateLimit() {
        assertTrue(guard.unknown("dropTables", request("/services/mcp/shop"))
                        .isEmpty());

        verify(limits).admit("acme", "ada");
    }

    @Test
    void aCallNamingNoToolOverTheRateLimitIsRefusedAndNotRecordedAsUnknown() {
        when(limits.admit("acme", "ada")).thenReturn(Optional.of(Refusal.conflict("application-core:refusals.mcp.personRateLimited",
                "Too many tool calls: at most {limit} a minute are allowed for one person. Try again in {seconds} s.", "limit", 60,
                "seconds", 5L)));
        when(limits.recordsRefusal("acme", "ada")).thenReturn(true, false);

        ToolResult first = guard.unknown("dropTables", request("/services/mcp/shop"))
                                .orElseThrow();
        ToolResult second = guard.unknown("dropTables2", request("/services/mcp/shop"))
                                 .orElseThrow();

        assertTrue(first.error());
        assertTrue(first.text()
                        .startsWith("Too many tool calls"));
        assertTrue(second.error());
        McpCallRecord.Call call = recorded();
        assertEquals(McpCall.Outcome.RATE_LIMITED, call.outcome());
        assertEquals("dropTables", call.tool());
    }

    @Test
    void aCallNamingNoToolIsRecorded() {
        guard.unknown("dropTables", request("/services/mcp/shop"));

        McpCallRecord.Call call = recorded();
        assertEquals(McpCall.Outcome.UNKNOWN_TOOL, call.outcome());
        assertEquals("dropTables", call.tool());
        assertNull(call.application());
    }

    @Test
    void theCallerIsNamedWithHowTheySignedIn() {
        MockHttpServletRequest request = request("/services/mcp/shop");
        request.addHeader("Authorization", "Basic YWRhOnNlY3JldA==");

        guard.call(tool, request, () -> new ToolResult("{}", false));

        ArgumentCaptor<McpCaller> caller = ArgumentCaptor.forClass(McpCaller.class);
        verify(record).record(caller.capture(), any(), any());
        assertEquals("acme", caller.getValue()
                                   .tenantId());
        assertEquals("ada", caller.getValue()
                                  .username());
        assertEquals(McpCall.SignIn.BASIC, caller.getValue()
                                                 .signIn());
    }

    private McpCallRecord.Call recorded() {
        ArgumentCaptor<McpCallRecord.Call> call = ArgumentCaptor.forClass(McpCallRecord.Call.class);
        verify(record).record(any(), call.capture(), any());
        return call.getValue();
    }

    private static MockHttpServletRequest request(String path) {
        return new MockHttpServletRequest("POST", path);
    }
}
