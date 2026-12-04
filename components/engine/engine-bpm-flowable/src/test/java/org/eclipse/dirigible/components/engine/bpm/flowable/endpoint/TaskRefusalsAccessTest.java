/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * A task that is not the caller's to act on is told apart (dirigible #8856): claimed by another
 * candidate or completed is a 409 the person reads, an unknown task a 404 and a task addressed to
 * others only a 403, neither of them with a sentence.
 */
class TaskRefusalsAccessTest {

    private static final String TASK_ID = "4711";

    private final BpmService bpmService = mock(BpmService.class);

    @BeforeEach
    void theCallerHasNoTasks() {
        when(bpmService.findTasks(PrincipalType.CANDIDATE_GROUPS)).thenReturn(List.of());
        when(bpmService.findTasks(PrincipalType.ASSIGNEE)).thenReturn(List.of());
    }

    @Test
    void aTaskAnotherCandidateClaimedIsAConflict() {
        when(bpmService.isTaskClaimedByAnotherCandidate(TASK_ID)).thenReturn(true);
        when(bpmService.isTaskActive(TASK_ID)).thenReturn(true);

        Refusal refusal = assertThrows(Refusal.class, () -> TaskRefusals.verifyAddressedToCaller(TASK_ID, bpmService));

        assertEquals(HttpStatus.CONFLICT, refusal.getStatus());
        assertEquals("application-core:refusals.bpm.taskClaimed", refusal.getMessageKey());
    }

    @Test
    void aCompletedTaskIsAConflict() {
        when(bpmService.isTaskCompleted(TASK_ID)).thenReturn(true);

        Refusal refusal = assertThrows(Refusal.class, () -> TaskRefusals.verifyAddressedToCaller(TASK_ID, bpmService));

        assertEquals("application-core:refusals.bpm.taskCompleted", refusal.getMessageKey());
    }

    @Test
    void anUnknownTaskIsNotFoundWithoutASentence() {
        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> TaskRefusals.verifyAddressedToCaller(TASK_ID, bpmService));

        assertEquals(HttpStatus.NOT_FOUND, thrown.getStatusCode());
        assertNull(thrown.getReason());
    }

    @Test
    void aTaskAddressedToOthersOnlyIsForbiddenWithoutASentence() {
        when(bpmService.isTaskActive(TASK_ID)).thenReturn(true);

        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> TaskRefusals.verifyAddressedToCaller(TASK_ID, bpmService));

        assertEquals(HttpStatus.FORBIDDEN, thrown.getStatusCode());
        assertNull(thrown.getReason());
    }
}
