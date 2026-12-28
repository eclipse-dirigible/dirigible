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

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.engine.bpm.flowable.domain.Bpmn;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.BpmnShapes;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.BpmnShapes.Finding;
import org.eclipse.dirigible.components.problems.domain.Problem;
import org.eclipse.dirigible.components.problems.service.ProblemService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Says in the Problems view which process definitions have a shape the engine does not run as the
 * BPMN says ({@link BpmnShapes}). They are warnings: the definition is deployed all the same,
 * because instances that never reach the shape run well.
 */
@Component
class BpmnShapeProblems {

    /** Of its own, as the synchronization category is cleared of every artefact that did not fail. */
    static final String CATEGORY = "Process";

    private static final Logger logger = LoggerFactory.getLogger(BpmnShapeProblems.class);

    /** The size of the cause column of a problem. */
    private static final int MAX_CAUSE_LENGTH = 1024;

    private final ProblemService problemService;

    BpmnShapeProblems(ProblemService problemService) {
        this.problemService = problemService;
    }

    /**
     * Makes the Problems view say what applies to the given definitions, and nothing else. An entry
     * that still applies is left as it is, with the status its reader gave it.
     *
     * @param definitions every definition there is
     */
    void reconcile(List<Bpmn> definitions) {
        Map<String, List<Problem>> recorded = problemService.findByCategory(CATEGORY)
                                                            .stream()
                                                            .collect(Collectors.groupingBy(Problem::getLocation));
        Set<String> locations = definitions.stream()
                                           .map(Bpmn::getLocation)
                                           .collect(Collectors.toSet());
        recorded.keySet()
                .stream()
                .filter(location -> !locations.contains(location))
                .forEach(this::clear);
        for (Bpmn definition : definitions) {
            reconcile(definition, recorded.getOrDefault(definition.getLocation(), List.of()));
        }
    }

    private void reconcile(Bpmn definition, List<Problem> recorded) {
        String location = definition.getLocation();
        List<Problem> current = BpmnModels.read(location, definition.getContent())
                                          .map(model -> BpmnShapes.check(location, model))
                                          .orElse(List.of())
                                          .stream()
                                          .map(finding -> toProblem(location, finding))
                                          .toList();
        if (texts(current).equals(texts(recorded))) {
            return;
        }
        clear(location);
        for (Problem problem : current) {
            logger.warn("Process definition {}", problem.getCause());
            problemService.save(problem);
        }
    }

    private void clear(String location) {
        problemService.deleteByLocationAndTypeAndCategory(location, Bpmn.ARTEFACT_TYPE, CATEGORY);
    }

    private static List<String> texts(List<Problem> problems) {
        return problems.stream()
                       .map(problem -> problem.getLine() + ':' + problem.getColumn() + ' ' + problem.getCause())
                       .sorted()
                       .toList();
    }

    private static Problem toProblem(String location, Finding finding) {
        String message = finding.message();
        String cause = message.length() > MAX_CAUSE_LENGTH ? message.substring(0, MAX_CAUSE_LENGTH) : message;
        return new Problem(location, Bpmn.ARTEFACT_TYPE, position(finding.line()), position(finding.column()), cause, "", CATEGORY,
                "engine-bpm-flowable", "", "");
    }

    private static String position(int position) {
        return position > 0 ? String.valueOf(position) : "";
    }
}
