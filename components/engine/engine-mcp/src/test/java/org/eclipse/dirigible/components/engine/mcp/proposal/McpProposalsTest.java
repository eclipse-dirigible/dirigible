/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCall;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallRecord;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCaller;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposals.Decision;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class McpProposalsTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    private static final McpCaller CLERK = new McpCaller("tenant-1", "clerk", McpCall.SignIn.BASIC, null, null, "Desk assistant");

    private final McpProposalRepository repository = mock(McpProposalRepository.class);

    private final McpCallRecord record = mock(McpCallRecord.class);

    private final McpProposals proposals =
            new McpProposals(repository, record, mock(PlatformTransactionManager.class), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void aProposalWaitsForItsLifetimeAndNoLonger() {
        when(repository.save(any(McpProposal.class))).then(returnsFirstArg());

        McpProposal stored = proposals.store(CLERK, false, "shop", "open_order", "{\"Note\":\"n\"}");

        assertEquals(NOW.plus(McpProposals.lifetime()), stored.getExpiresAt());
        assertEquals("clerk", stored.getUsername());
        assertEquals("tenant-1", stored.getTenantId());
        assertFalse(proposals.isExpired(stored));
        assertFalse(stored.isExpired(NOW.plus(McpProposals.lifetime())
                                        .minusSeconds(1)));
        assertTrue(stored.isExpired(NOW.plus(McpProposals.lifetime())));
    }

    @Test
    void aProposalPastItsTimeIsNotAmongTheOnesThatWait() {
        McpProposal waiting = proposal(1, NOW.plusSeconds(60));
        McpProposal late = proposal(2, NOW);
        when(repository.findOf("tenant-1", "clerk")).thenReturn(List.of(late, waiting));

        assertEquals(List.of(waiting), proposals.waitingOf("tenant-1", "clerk"));
        assertTrue(proposals.isExpired(late));
    }

    @Test
    void aPersonWithTheMostProposalsWaitingIsFull() {
        when(repository.countWaiting("tenant-1", "clerk", NOW)).thenReturn((long) McpProposals.maxWaiting() - 1);
        assertFalse(proposals.isFull("tenant-1", "clerk"));

        when(repository.countWaiting("tenant-1", "clerk", NOW)).thenReturn((long) McpProposals.maxWaiting());
        assertTrue(proposals.isFull("tenant-1", "clerk"));
    }

    @Test
    void aDecisionReadsTheProposalLockedAndRemovesItOnlyWhenItSaysSo() {
        McpProposal waiting = proposal(7, NOW.plusSeconds(60));
        when(repository.findForUpdate(7, "tenant-1", "clerk")).thenReturn(Optional.of(waiting));

        assertEquals("refused", proposals.decide(7, "tenant-1", "clerk", found -> Decision.keep("refused")));
        verify(repository, never()).delete(any(McpProposal.class));

        assertEquals("written", proposals.decide(7, "tenant-1", "clerk", found -> Decision.remove("written")));
        verify(repository).delete(waiting);
    }

    @Test
    void aDecisionOnAProposalOfSomebodyElseFindsNone() {
        when(repository.findForUpdate(7, "tenant-1", "somebody-else")).thenReturn(Optional.empty());

        assertEquals(Boolean.TRUE, proposals.decide(7, "tenant-1", "somebody-else", found -> Decision.remove(found.isEmpty())));

        verify(repository, never()).delete(any(McpProposal.class));
    }

    @Test
    void aProposalNobodyConfirmedInTimeIsRemovedAndRecordedByTheInstanceThatRemovedIt() {
        McpProposal mine = proposal(3, NOW.minus(Duration.ofMinutes(5)));
        McpProposal anotherInstances = proposal(4, NOW.minus(Duration.ofMinutes(5)));
        when(repository.findExpired(NOW)).thenReturn(List.of(mine, anotherInstances));
        when(repository.deleteOne(3)).thenReturn(1);
        when(repository.deleteOne(4)).thenReturn(0);

        proposals.expire();

        ArgumentCaptor<McpCallRecord.Call> recorded = ArgumentCaptor.forClass(McpCallRecord.Call.class);
        verify(record, times(1)).record(eq(CLERK), recorded.capture(), eq(NOW));
        assertEquals(McpCall.Outcome.EXPIRED, recorded.getValue()
                                                      .outcome());
        assertEquals(3L, recorded.getValue()
                                 .proposalId());
        assertEquals("open_order", recorded.getValue()
                                           .tool());
    }

    private static McpProposal proposal(long id, Instant expiresAt) {
        McpProposal proposal = new McpProposal(CLERK, false, "shop", "open_order", "{}", NOW.minus(Duration.ofHours(1)), expiresAt);
        ReflectionTestUtils.setField(proposal, "id", id);
        return proposal;
    }
}
