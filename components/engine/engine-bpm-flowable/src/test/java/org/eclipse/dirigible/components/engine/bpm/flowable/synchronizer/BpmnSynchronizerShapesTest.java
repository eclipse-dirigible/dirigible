/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.synchronizer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.List;

import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.BpmScriptExecutor;
import org.eclipse.dirigible.components.engine.bpm.flowable.domain.Bpmn;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmnService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

/** When the shapes of the stored definitions are checked. */
@ExtendWith(MockitoExtension.class)
class BpmnSynchronizerShapesTest {

    @Mock
    private BpmnService bpmnService;

    @Mock
    private BpmService bpmService;

    @Mock
    private ObjectProvider<BpmScriptExecutor> scriptExecutor;

    @Mock
    private BpmnShapeProblems shapeProblems;

    @InjectMocks
    private BpmnSynchronizer synchronizer;

    /** What an earlier version deployed is unchanged, so no other phase of a pass sees it. */
    @Test
    void theFirstPassChecksUnchangedDefinitionsAndTheNextOneDoesNot() {
        List<Bpmn> stored = List.of(new Bpmn());
        when(bpmnService.getAll()).thenReturn(stored);

        synchronizer.finishing();
        synchronizer.finishing();

        verify(shapeProblems, times(1)).reconcile(stored);
    }

    @Test
    void aChangedDefinitionIsCheckedAgain() throws ParseException {
        when(bpmnService.save(any())).thenAnswer(call -> call.getArgument(0));
        synchronizer.finishing();

        synchronizer.parseImpl("/p/changed.bpmn", "<definitions/>".getBytes(StandardCharsets.UTF_8));
        synchronizer.finishing();

        verify(shapeProblems, times(2)).reconcile(any());
    }

    @Test
    void aFailedCheckIsRepeatedByTheNextPass() {
        doThrow(new IllegalStateException("no connection")).doNothing()
                                                           .when(shapeProblems)
                                                           .reconcile(any());

        synchronizer.finishing();
        synchronizer.finishing();
        synchronizer.finishing();

        verify(shapeProblems, times(2)).reconcile(any());
    }
}
