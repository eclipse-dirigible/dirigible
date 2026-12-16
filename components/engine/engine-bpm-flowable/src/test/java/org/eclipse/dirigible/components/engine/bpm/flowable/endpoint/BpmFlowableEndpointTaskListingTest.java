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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskDTO;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.Test;

/**
 * A task listing names each task's process and business key without one query per task, and never
 * fails for a task whose instance is gone or that has none.
 */
class BpmFlowableEndpointTaskListingTest {

    private static final String DEFINITION = "Order:1:4";

    private final BpmService bpmService = mock(BpmService.class);

    private final BpmFlowableEndpoint endpoint = new BpmFlowableEndpoint(mock(BpmProviderFlowable.class), bpmService);

    @Test
    void theKeysAndNamesAreReadOncePerListing() {
        List<Task> listing = List.of(task("t1", "i1", DEFINITION), task("t2", "i1", DEFINITION), task("t3", "i2", DEFINITION));
        when(bpmService.findTasks(any(PrincipalType.class))).thenReturn(listing);
        when(bpmService.getBusinessKeys(Set.of("i1", "i2"))).thenReturn(Map.of("i1", "bk-1", "i2", "bk-2"));
        when(bpmService.getProcessDefinitionName(DEFINITION)).thenReturn("Order");

        List<TaskDTO> tasks = endpoint.getTasks(null)
                                      .getBody();

        assertEquals(List.of("bk-1", "bk-1", "bk-2"), tasks.stream()
                                                           .map(TaskDTO::getProcessInstanceBusinessKey)
                                                           .toList());
        assertEquals("Order", tasks.get(2)
                                   .getProcessDefinitionName());
        verify(bpmService, times(1)).getBusinessKeys(any());
        verify(bpmService, times(1)).getProcessDefinitionName(anyString());
        verify(bpmService, never()).getProcessInstanceById(anyString());
    }

    @Test
    void anInstanceThatEndedOrNeverExistedLeavesTheColumnsEmptyAndTheListingIntact() {
        List<Task> listing = List.of(task("gone", "ended", DEFINITION), task("standalone", null, null));
        when(bpmService.findTasks(any(PrincipalType.class))).thenReturn(listing);
        when(bpmService.getBusinessKeys(Set.of("ended"))).thenReturn(Map.of());
        when(bpmService.getProcessDefinitionName(DEFINITION)).thenReturn(null);

        List<TaskDTO> tasks = endpoint.getTasks(null)
                                      .getBody();

        assertEquals(2, tasks.size());
        assertNull(tasks.get(0)
                        .getProcessInstanceBusinessKey());
        assertNull(tasks.get(1)
                        .getProcessInstanceBusinessKey());
        assertNull(tasks.get(1)
                        .getProcessDefinitionName());
        verify(bpmService, never()).getProcessDefinitionName(null);
    }

    @Test
    void aListingWithoutInstancesAsksNoKeys() {
        List<Task> listing = List.of(task("standalone", null, null));
        when(bpmService.findTasks(any(PrincipalType.class))).thenReturn(listing);

        assertEquals(1, endpoint.getTasks(null)
                                .getBody()
                                .size());
        verify(bpmService, never()).getBusinessKeys(any());
    }

    private static Task task(String id, String instanceId, String definitionId) {
        Task task = mock(Task.class);
        when(task.getId()).thenReturn(id);
        when(task.getProcessInstanceId()).thenReturn(instanceId);
        when(task.getProcessDefinitionId()).thenReturn(definitionId);
        return task;
    }
}
