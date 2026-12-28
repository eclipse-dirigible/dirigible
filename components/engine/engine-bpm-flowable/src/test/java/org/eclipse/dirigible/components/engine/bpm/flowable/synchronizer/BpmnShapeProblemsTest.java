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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.dirigible.components.engine.bpm.flowable.domain.Bpmn;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine;
import org.eclipse.dirigible.components.problems.domain.Problem;
import org.eclipse.dirigible.components.problems.service.ProblemService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BpmnShapeProblemsTest {

    private static final String LOCATION = "/orders/undo.bpmn";
    private static final String WAITING_HANDLER = undoneBy(ShapeEngine.handlerTask("undoBook"));

    @Mock
    private ProblemService problemService;

    @InjectMocks
    private BpmnShapeProblems shapeProblems;

    @Test
    void aShapeIsRecordedOnceWithItsPlaceInTheFile() {
        shapeProblems.reconcile(List.of(definition(LOCATION, WAITING_HANDLER)));
        Problem recorded = saved();

        assertEquals(LOCATION, recorded.getLocation());
        assertEquals(BpmnShapeProblems.CATEGORY, recorded.getCategory());
        assertTrue(recorded.getCause()
                           .contains("[undoBook]"),
                recorded.getCause());
        assertTrue(Integer.parseInt(recorded.getLine()) > 0);

        when(problemService.findByCategory(BpmnShapeProblems.CATEGORY)).thenReturn(List.of(recorded));
        shapeProblems.reconcile(List.of(definition(LOCATION, WAITING_HANDLER)));
        assertEquals(recorded, saved(), "the entry is not written again, so its status stays");
    }

    /** Two platform instances on one database may both record a shape when they start. */
    @Test
    void anEntryRecordedTwiceIsRecordedOnceByTheNextCheck() {
        shapeProblems.reconcile(List.of(definition(LOCATION, WAITING_HANDLER)));
        Problem recorded = saved();
        clearInvocations(problemService);

        when(problemService.findByCategory(BpmnShapeProblems.CATEGORY)).thenReturn(List.of(recorded, recorded));
        shapeProblems.reconcile(List.of(definition(LOCATION, WAITING_HANDLER)));

        verify(problemService).deleteByLocationAndTypeAndCategory(LOCATION, Bpmn.ARTEFACT_TYPE, BpmnShapeProblems.CATEGORY);
        assertEquals(recorded.getCause(), saved().getCause());
    }

    @Test
    void theEntryGoesWithTheShape() {
        recorded();

        shapeProblems.reconcile(List.of(definition(LOCATION, undoneBy(ShapeEngine.handlerStep("undoBook")))));

        verify(problemService).deleteByLocationAndTypeAndCategory(LOCATION, Bpmn.ARTEFACT_TYPE, BpmnShapeProblems.CATEGORY);
        verify(problemService, never()).save(any());
    }

    @Test
    void theEntryGoesWithTheFile() {
        recorded();

        shapeProblems.reconcile(List.of());

        verify(problemService).deleteByLocationAndTypeAndCategory(LOCATION, Bpmn.ARTEFACT_TYPE, BpmnShapeProblems.CATEGORY);
    }

    @Test
    void anUnreadableFileIsLeftToTheDeployment() {
        shapeProblems.reconcile(List.of(definition(LOCATION, "<definitions")));

        verify(problemService, never()).save(any());
    }

    private void recorded() {
        when(problemService.findByCategory(BpmnShapeProblems.CATEGORY)).thenReturn(
                List.of(new Problem(LOCATION, Bpmn.ARTEFACT_TYPE, "1", "1", "a shape", "", BpmnShapeProblems.CATEGORY, "", "", "")));
    }

    private Problem saved() {
        ArgumentCaptor<Problem> problem = ArgumentCaptor.forClass(Problem.class);
        verify(problemService).save(problem.capture());
        return problem.getValue();
    }

    private static String undoneBy(String handler) {
        return ShapeEngine.definition(
                ShapeEngine.path(ShapeEngine.step("book") + ShapeEngine.compensate("book", "undoBook") + handler + ShapeEngine.undo("undo"),
                        "book", "undo"));
    }

    private static Bpmn definition(String location, String content) {
        Bpmn bpmn = new Bpmn();
        bpmn.setLocation(location);
        bpmn.setContent(content);
        return bpmn;
    }
}
