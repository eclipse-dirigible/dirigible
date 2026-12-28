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
import java.util.stream.Stream;

import org.flowable.bpmn.model.Activity;
import org.flowable.bpmn.model.AdhocSubProcess;
import org.flowable.bpmn.model.BoundaryEvent;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.CallActivity;
import org.flowable.bpmn.model.CancelEventDefinition;
import org.flowable.bpmn.model.CaseServiceTask;
import org.flowable.bpmn.model.CompensateEventDefinition;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.Event;
import org.flowable.bpmn.model.EventDefinition;
import org.flowable.bpmn.model.EventGateway;
import org.flowable.bpmn.model.EventSubProcess;
import org.flowable.bpmn.model.ExclusiveGateway;
import org.flowable.bpmn.model.ExternalWorkerServiceTask;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowElementsContainer;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.ReceiveTask;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.ThrowEvent;
import org.flowable.bpmn.model.UserTask;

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
            checkCompensation(location, process, findings);
            checkReceivedMessages(location, model, process, findings);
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

    // Messages

    /** The engine refuses a catch event with the same mistake and says nothing about a receive task. */
    private static void checkReceivedMessages(String location, BpmnModel model, Process process, List<Finding> findings) {
        for (ReceiveTask task : process.findFlowElementsOfType(ReceiveTask.class, true)) {
            String messageRef = task.getAttributeValue(null, "messageRef");
            if (messageRef != null && !messageRef.isBlank() && !model.containsMessageId(localPart(messageRef))) {
                findings.add(finding(location, task,
                        "it waits for message [" + messageRef
                                + "], which the file does not declare. Declare it beside the process, <message id=\""
                                + localPart(messageRef) + "\" name=\"...\"/>, or correct the messageRef."));
            }
        }
    }

    private static String localPart(String reference) {
        return reference.substring(reference.indexOf(':') + 1);
    }

    // Compensation

    private static void checkCompensation(String location, Process process, List<Finding> findings) {
        checkHandlersOfSubProcesses(location, process, findings);
        for (Event event : process.findFlowElementsOfType(Event.class, true)) {
            if (throwsCompensation(event)) {
                checkWaitingHandlers(location, process, event, findings);
                checkNestedActivities(location, process, event, findings);
                checkTellableApart(location, process, event, findings);
            } else if (event instanceof EndEvent && firstDefinition(event) instanceof CancelEventDefinition) {
                checkWaitingHandlers(location, process, event, findings);
            }
        }
    }

    private static void checkWaitingHandlers(String location, Process process, Event event, List<Finding> findings) {
        for (Activity activity : compensatedBy(process, event)) {
            findHandler(process, activity).filter(BpmnShapes::waits)
                                          .ifPresent(handler -> findings.add(finding(location, handler,
                                                  "it undoes [" + activity.getId() + "] and does not complete at once (a task, a message, "
                                                          + "an asynchronous step or another process), and event [" + event.getId()
                                                          + "] does not wait for it. " + consequence(event)
                                                          + " Put the work into a subprocess with isForCompensation=\"true\" and associate "
                                                          + "that one with the compensation event instead.")));
        }
    }

    private static String consequence(Event event) {
        return event instanceof EndEvent && isCompensation(event) ? "The end event therefore undoes nothing."
                : "The engine loses the handler, or fails with a database constraint error, when the path of the event ends first.";
    }

    private static void checkTellableApart(String location, Process process, Event event, List<Finding> findings) {
        if (!(event instanceof EndEvent endEvent)) {
            return;
        }
        List<Activity> activities = notTellableApart(process, endEvent);
        if (!activities.isEmpty()) {
            String around = endEvent.getSubProcess()
                                    .getId();
            findings.add(finding(location, event, "it undoes nothing: it is in subprocess [" + around
                    + "], and the engine does not keep for " + "which run of [" + around + "] " + ids(activities)
                    + " was completed, so the work of another item could be undone. Put the steps with a handler directly into [" + around
                    + "], or, if [" + around
                    + "] runs once in an instance, throw the compensation with an intermediate event before a plain " + "end event."));
        }
    }

    private static List<String> ids(List<Activity> activities) {
        return activities.stream()
                         .map(Activity::getId)
                         .toList();
    }

    /** The engine undoes a subprocess by undoing what is in it, whatever handler it has of its own. */
    private static void checkHandlersOfSubProcesses(String location, Process process, List<Finding> findings) {
        for (SubProcess subProcess : process.findFlowElementsOfType(SubProcess.class, true)) {
            findAssociatedHandler(process, subProcess).ifPresent(handler -> findings.add(finding(location, handler,
                    "it never runs: it is the handler of subprocess [" + subProcess.getId()
                            + "], and the engine undoes a subprocess by running the handlers of the activities in it. Associate a handler "
                            + "with each activity of [" + subProcess.getId() + "] that has something to undo instead.")));
        }
    }

    private static void checkNestedActivities(String location, Process process, Event event, List<Finding> findings) {
        for (Activity activity : compensatedBy(process, event)) {
            if (activity instanceof SubProcess outer) {
                for (SubProcess inner : outer.findAllSubFlowElementInFlowMapOfType(SubProcess.class)) {
                    List<String> skipped = activitiesOf(inner).filter(nested -> findHandler(process, nested).isPresent())
                                                              .map(Activity::getId)
                                                              .toList();
                    if (!skipped.isEmpty()) {
                        findings.add(finding(location, event,
                                "it does not undo " + skipped + ": the engine compensates one subprocess level down, and " + skipped
                                        + " is in [" + inner.getId() + "] inside [" + outer.getId() + "]. Throw the compensation inside ["
                                        + outer.getId() + "], or name the subprocess in an event of its own: activityRef=\"" + inner.getId()
                                        + "\"."));
                    }
                }
            }
        }
    }

    /**
     * The activities an end event has to undo, when they can be undone at the end of its path.
     *
     * @param process the process
     * @param endEvent the end event
     * @return the activities, empty when the event throws no compensation, a handler would outlive the
     *         path (the engine then fails the instance), or work of another item could be undone. The
     *         last two are said by {@link #check}
     */
    static List<Activity> compensatedAtEnd(Process process, EndEvent endEvent) {
        if (!isCompensation(endEvent)) {
            return List.of();
        }
        List<Activity> activities = compensatedBy(process, endEvent);
        boolean outlived = activities.stream()
                                     .flatMap(activity -> findHandler(process, activity).stream())
                                     .anyMatch(BpmnShapes::waits);
        return outlived || !notTellableApart(process, endEvent).isEmpty() ? List.of() : activities;
    }

    /**
     * The activities of an end event in a subprocess whose completions the engine keeps without telling
     * which run of that subprocess they belong to: a subprocess in it, and what is in another
     * subprocess.
     */
    private static List<Activity> notTellableApart(Process process, EndEvent endEvent) {
        List<SubProcess> around = new ArrayList<>();
        for (SubProcess outer = endEvent.getSubProcess(); outer != null; outer = outer.getSubProcess()) {
            around.add(outer);
        }
        if (around.isEmpty()) {
            return List.of();
        }
        return compensatedBy(process, endEvent).stream()
                                               .filter(activity -> isUndone(process, activity))
                                               .filter(activity -> activity.getSubProcess() != null)
                                               .filter(activity -> activity instanceof SubProcess
                                                       || !around.contains(activity.getSubProcess()))
                                               .toList();
    }

    /** Whether the engine keeps anything to undo when the activity is completed. */
    private static boolean isUndone(Process process, Activity activity) {
        return activity instanceof SubProcess subProcess ? activitiesOf(subProcess).anyMatch(inner -> isUndone(process, inner))
                : findHandler(process, activity).isPresent();
    }

    /** The activities an event compensates: the one it names, else those beside it. */
    private static List<Activity> compensatedBy(Process process, Event event) {
        String activityRef = firstDefinition(event) instanceof CompensateEventDefinition definition ? definition.getActivityRef() : null;
        if (activityRef != null && !activityRef.isEmpty()) {
            return process.getFlowElement(activityRef, true) instanceof Activity activity ? List.of(undoneBy(process, activity))
                    : List.of();
        }
        return activitiesOf(event.getSubProcess() == null ? process : event.getSubProcess()).toList();
    }

    /** The engine also accepts the handler itself as the reference. */
    private static Activity undoneBy(Process process, Activity activity) {
        if (!activity.isForCompensation()) {
            return activity;
        }
        return process.findAssociationsWithTargetRefRecursive(activity.getId())
                      .stream()
                      .map(association -> process.getFlowElement(association.getSourceRef(), true))
                      .filter(BoundaryEvent.class::isInstance)
                      .map(boundary -> ((BoundaryEvent) boundary).getAttachedToRef())
                      .findFirst()
                      .orElse(activity);
    }

    private static Stream<Activity> activitiesOf(FlowElementsContainer container) {
        return container.getFlowElements()
                        .stream()
                        .filter(Activity.class::isInstance)
                        .map(Activity.class::cast);
    }

    /** The handler the engine runs to undo the activity. */
    private static Optional<Activity> findHandler(Process process, Activity activity) {
        return activity instanceof SubProcess ? Optional.empty() : findAssociatedHandler(process, activity);
    }

    private static Optional<Activity> findAssociatedHandler(Process process, Activity activity) {
        return activity.getBoundaryEvents()
                       .stream()
                       .filter(BpmnShapes::isCompensation)
                       .flatMap(boundary -> process.findAssociationsWithSourceRefRecursive(boundary.getId())
                                                   .stream())
                       .map(association -> process.getFlowElement(association.getTargetRef(), true))
                       .filter(target -> target instanceof Activity handler && handler.isForCompensation())
                       .map(Activity.class::cast)
                       .findFirst();
    }

    /**
     * Whether a handler is still active when the transaction that started it ends. A subprocess as a
     * handler may be: it is a scope of its own, which the engine keeps.
     */
    private static boolean waits(Activity handler) {
        if (handler instanceof SubProcess) {
            return false;
        }
        return handler.isAsynchronous() || handler instanceof UserTask || handler instanceof ReceiveTask || handler instanceof CallActivity
                || handler instanceof ExternalWorkerServiceTask || handler instanceof CaseServiceTask
                || handler instanceof ServiceTask task && task.isTriggerable();
    }

    private static boolean throwsCompensation(Event event) {
        return isCompensation(event) && (event instanceof ThrowEvent || event instanceof EndEvent);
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
