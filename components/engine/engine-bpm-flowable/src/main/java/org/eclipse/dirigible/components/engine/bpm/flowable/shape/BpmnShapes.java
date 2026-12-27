/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.shape;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.flowable.bpmn.model.Activity;
import org.flowable.bpmn.model.AdhocSubProcess;
import org.flowable.bpmn.model.BoundaryEvent;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.CompensateEventDefinition;
import org.flowable.bpmn.model.Event;
import org.flowable.bpmn.model.EventDefinition;
import org.flowable.bpmn.model.EventGateway;
import org.flowable.bpmn.model.EventSubProcess;
import org.flowable.bpmn.model.ExclusiveGateway;
import org.flowable.bpmn.model.ExternalWorkerServiceTask;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.SubProcess;

/**
 * The shapes of a process the engine accepts and then runs differently from what the BPMN says. The
 * one place that knows them: {@link BpmnShapeCorrections} runs a shape correctly where the engine
 * can be made to, and {@link #check} says what a developer has to change, for the Problems view.
 */
public final class BpmnShapes {

    private BpmnShapes() {}

    /**
     * What a developer has to know about one element of a definition.
     *
     * @param elementId the id of the element
     * @param line its line in the file, 0 when unknown
     * @param column its column in the file, 0 when unknown
     * @param message the file, the element, the reason and the way out
     */
    public record Finding(String elementId, int line, int column, String message) {
    }

    /**
     * Checks a definition as its file has it.
     *
     * @param location the location of the file, named in every message
     * @param model the parsed file
     * @return the findings, empty when the engine runs the definition as it is written
     */
    public static List<Finding> check(String location, BpmnModel model) {
        List<Finding> findings = new ArrayList<>();
        for (Process process : model.getProcesses()) {
            checkExclusive(location, process, findings);
        }
        return findings;
    }

    // Steps beside each other

    private static void checkExclusive(String location, Process process, List<Finding> findings) {
        findPartingElement(process).ifPresent(parting -> {
            for (FlowNode node : process.findFlowElementsOfType(FlowNode.class, true)) {
                if (runsNotExclusive(node)) {
                    findings.add(finding(location, node,
                            "it is not exclusive, and process [" + process.getId()
                                    + "] has paths that run beside each other (they part at [" + parting.getId()
                                    + "]). The platform runs the steps of such a process one after another, never two of one instance at "
                                    + "once, because two that end together leave the instance open for good. Remove exclusive=\"false\" "
                                    + "(or asyncLeaveExclusive=\"false\") from it, and put work that has to run at once into one step."));
                }
            }
        });
    }

    private static boolean runsNotExclusive(FlowNode node) {
        boolean queued = node.isAsynchronous() || node instanceof ExternalWorkerServiceTask;
        return queued && node.isNotExclusive() || node.isAsynchronousLeave() && node.isAsynchronousLeaveNotExclusive();
    }

    /**
     * An element from which on two paths of one instance can be active beside each other.
     *
     * @param process the process
     * @return the first such element, empty when an instance only ever has one active path
     */
    static Optional<FlowElement> findPartingElement(Process process) {
        return process.findFlowElementsOfType(FlowElement.class, true)
                      .stream()
                      .filter(BpmnShapes::partsPaths)
                      .findFirst();
    }

    private static boolean partsPaths(FlowElement element) {
        if (element instanceof BoundaryEvent boundary) {
            return !boundary.isCancelActivity() && !isCompensation(boundary);
        }
        if (element instanceof EventSubProcess eventSubProcess) {
            return eventSubProcess.getFlowElements()
                                  .stream()
                                  .anyMatch(child -> child instanceof StartEvent start && !start.isInterrupting());
        }
        if (element instanceof AdhocSubProcess) {
            return true;
        }
        if (element instanceof Activity activity && (runsItemsTogether(activity) || compensatesBesideTheThrow(activity))) {
            return true;
        }
        return element instanceof FlowNode node && node.getOutgoingFlows()
                                                       .size() > 1
                && !(node instanceof ExclusiveGateway) && !(node instanceof EventGateway);
    }

    private static boolean runsItemsTogether(Activity activity) {
        return activity.getLoopCharacteristics() != null && !activity.getLoopCharacteristics()
                                                                     .isSequential();
    }

    private static boolean compensatesBesideTheThrow(Activity activity) {
        return activity.isForCompensation() && (activity.isAsynchronous() || activity instanceof SubProcess);
    }

    /**
     * Whether the event is a compensation event.
     *
     * @param event the event
     * @return true, if it is
     */
    static boolean isCompensation(Event event) {
        return firstDefinition(event) instanceof CompensateEventDefinition;
    }

    private static EventDefinition firstDefinition(Event event) {
        return event.getEventDefinitions()
                    .isEmpty() ? null
                            : event.getEventDefinitions()
                                   .get(0);
    }

    private static Finding finding(String location, FlowElement element, String reason) {
        return new Finding(element.getId(), element.getXmlRowNumber(), element.getXmlColumnNumber(),
                "[" + location + "] element [" + element.getId() + "]: " + reason);
    }
}
