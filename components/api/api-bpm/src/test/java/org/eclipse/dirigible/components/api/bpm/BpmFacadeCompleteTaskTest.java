/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.bpm;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Map;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * The SDK's task completion goes through the door the Inbox uses (issue #9691), so it is held to
 * the same rules - separation, the claim, the writable variables - and records its completer.
 */
class BpmFacadeCompleteTaskTest {

    private BpmProviderFlowable bpmProviderFlowable;

    private BpmService bpmService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void createFacade() {
        bpmProviderFlowable = mock(BpmProviderFlowable.class);
        bpmService = mock(BpmService.class);
        new BpmFacade(bpmProviderFlowable, bpmService, mock(TenantContext.class), mock(ObjectProvider.class)).afterPropertiesSet();
    }

    @Test
    void aCompletionIsTheInboxCompletionWithItsVariablesRead() {
        BpmFacade.completeTask("task-1", "{\"action\":\"approve\",\"Id\":33}");

        verify(bpmService).completeTask("task-1", Map.of("action", "approve", "Id", 33L));
        verifyNoInteractions(bpmProviderFlowable);
    }

    @Test
    void aCompletionWithoutVariablesIsTheInboxCompletionWithoutData() {
        BpmFacade.completeTask("task-1", null);

        verify(bpmService).completeTask("task-1", null);
    }
}
