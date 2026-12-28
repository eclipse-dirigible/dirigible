/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.delegate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.flowable.bpmn.model.BoundaryEvent;
import org.flowable.bpmn.model.CallActivity;
import org.flowable.bpmn.model.ErrorEventDefinition;
import org.flowable.bpmn.model.Event;
import org.flowable.bpmn.model.EventSubProcess;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowElementsContainer;
import org.flowable.bpmn.model.MapExceptionEntry;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.event.impl.FlowableEventBuilder;
import org.flowable.engine.impl.bpmn.helper.ErrorPropagation;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.persistence.entity.ExecutionEntityManager;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.impl.util.ProcessDefinitionUtil;
import org.flowable.variable.service.impl.persistence.entity.VariableInstanceEntity;

/**
 * Decides who catches an error where the engine's own search does not follow the scopes of the
 * process (#9901).
 *
 * <p>
 * The engine starts at the raising step and asks each scope on the way out for an event that
 * catches the error. It makes two mistakes with an error event subprocess. It does not know that an
 * error comes from inside one, so an event subprocess that raises the error it handles catches it
 * itself, starts again and raises it again - without end, in one thread and one transaction. And it
 * takes an event subprocess of any subprocess inside the scope for one of the scope, so an error
 * may start the handler of a subprocess that is not even running. In BPMN an error goes to the
 * scopes around the step, and the error of an event subprocess to the scope around that one: the
 * search here does exactly that, and is the engine's otherwise.
 *
 * <p>
 * Another event subprocess of the same scope still catches another error of the first one, as in
 * the engine. When it raises an error the first one catches, that one is passed over as well, or
 * the two would raise each other without end: the execution of the second one remembers whom the
 * error has left ({@link #LEFT_HANDLERS_VARIABLE}), for as long as it runs. An error of the normal
 * flow or of another branch comes from no such execution and finds every event subprocess again.
 *
 * <p>
 * An error neither mistake concerns is given to the engine ({@link #isNeeded}). The engine has no
 * place to plug a search in - its behaviours call a static method - so the behaviours that raise
 * nearly every error are created with a call to this class
 * ({@link ResilientActivityBehaviorFactory}). What is left, such as the error of an execution
 * listener or of a multi-instance step, is stopped by {@link SelfCaughtErrorGuard}.
 */
final class HandlerErrorPropagation extends ErrorPropagation {

    /**
     * The local variable of an event subprocess's execution with the ids of the event subprocesses of
     * the same scope the error it caught had left, separated by commas.
     */
    static final String LEFT_HANDLERS_VARIABLE = "__errorHandlersLeft";

    /**
     * The attribute of a command with the ids of the executions an error leaves by a boundary event.
     */
    private static final String LEFT_SCOPES_ATTRIBUTE = HandlerErrorPropagation.class.getName() + ".leftScopes";

    private HandlerErrorPropagation() {}

    /**
     * Whether the engine's search may take a wrong event subprocess for an error of a step: when the
     * step runs as part of an error event subprocess, or when one belongs to a subprocess the step is
     * not in. The same is asked of the callers of the step's process. Decided by the model: a step of
     * an event subprocess runs only while that one does.
     *
     * @param execution the execution at the step
     * @return whether an error of the step is given to this class
     */
    static boolean isNeeded(DelegateExecution execution) {
        for (ExecutionEntity step = (ExecutionEntity) execution; step != null; step = callerOf(step)) {
            Set<SubProcess> around = new HashSet<>();
            for (FlowElement element = step.getCurrentFlowElement(); element != null; element = element.getSubProcess()) {
                if (element instanceof SubProcess subProcess) {
                    around.add(subProcess);
                }
            }
            for (EventSubProcess handler : ProcessDefinitionUtil.getProcess(step.getProcessDefinitionId())
                                                                .findFlowElementsOfType(EventSubProcess.class, true)) {
                boolean ofScopeAround = handler.getSubProcess() == null || around.contains(handler.getSubProcess());
                if (isErrorHandler(handler) && (around.contains(handler) || !ofScopeAround)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Gives an error to whoever catches it.
     *
     * @param error the error
     * @param execution the execution that raises it
     */
    static void raise(BpmnError error, DelegateExecution execution) {
        raise(new RaisedError(error, execution.getTenantId()), (ExecutionEntity) execution);
    }

    /**
     * Raises the error a step - or the call activity the step's process was called by - maps an
     * exception to. The counterpart of
     * {@link ErrorPropagation#mapException(Exception, ExecutionEntity, List)}.
     *
     * @param exception the exception
     * @param execution the execution of the failed step
     * @param mappings the step's mappings
     * @return whether the exception is mapped to an error
     */
    static boolean raiseMapped(Exception exception, DelegateExecution execution, List<MapExceptionEntry> mappings) {
        ExecutionEntity step = (ExecutionEntity) execution;
        String errorCode = findMatchingExceptionMapping(exception, mappings);
        if (errorCode == null) {
            step = callerOf(step);
            if (step != null && step.getCurrentFlowElement() instanceof CallActivity call && !call.getMapExceptions()
                                                                                                  .isEmpty()) {
                errorCode = findMatchingExceptionMapping(exception, call.getMapExceptions());
            }
        }
        if (errorCode == null) {
            return false;
        }
        raise(new RaisedError(errorCode, exception, step.getTenantId()), step);
        return true;
    }

    /**
     * Raises the error a failure is, or is mapped to, looking through its causes. The counterpart of
     * {@link ErrorPropagation#handleException(Throwable, ExecutionEntity, List)}.
     *
     * @param failure the failure
     * @param execution the execution of the failed step
     * @param mappings the step's mappings
     * @return whether the failure was an error
     */
    static boolean raiseFrom(Throwable failure, DelegateExecution execution, List<MapExceptionEntry> mappings) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof BpmnError error) {
                raise(error, execution);
                return true;
            }
            if (cause instanceof Exception exception && raiseMapped(exception, execution, mappings)) {
                return true;
            }
        }
        return false;
    }

    private static void raise(RaisedError error, ExecutionEntity raiser) {
        if (!isNeeded(raiser)) {
            propagateError(error, raiser);
            return;
        }
        if (isInLeftScope(raiser)) {
            return;
        }
        Catcher catcher = findCatcher(error.getErrorCode(), raiser);
        if (catcher == null) {
            BpmnError uncaught = new BpmnError(error.getErrorCode(),
                    "Step [" + raiser.getCurrentActivityId() + "] of process [" + processKey(raiser) + "] raised the error ["
                            + error.getErrorCode() + "], and no scope around it catches it. An event subprocess does not catch the"
                            + " error it raises itself");
            uncaught.setAdditionalDataContainer(error);
            throw uncaught;
        }
        catcher.endedInstances()
               .forEach(instance -> endCalledInstance(instance, raiser, error.getErrorCode()));
        if (catcher.event() instanceof StartEvent && !catcher.scope()
                                                             .isProcessInstanceType()) {
            // The engine ends one execution and not what runs below it: end the rest of the event
            // subprocess the error comes from.
            CommandContextUtil.getExecutionEntityManager()
                              .deleteChildExecutions(catcher.child(), null, true);
        }
        if (catcher.event() instanceof BoundaryEvent) {
            leftScopes().add(catcher.scope()
                                    .getId());
        }
        executeEventHandler(catcher.event(), catcher.scope(), catcher.child(), error);
    }

    /**
     * Who catches an error.
     *
     * @param event the catching start event of an event subprocess, or boundary event
     * @param scope the execution of the scope the event subprocess is in, or of the activity the
     *        boundary event is attached to
     * @param child the execution right below the scope the error comes from
     * @param endedInstances the called process instances the error leaves, innermost first
     */
    private record Catcher(Event event, ExecutionEntity scope, ExecutionEntity child, List<ExecutionEntity> endedInstances) {
    }

    private static Catcher findCatcher(String errorCode, ExecutionEntity raiser) {
        List<ExecutionEntity> endedInstances = new ArrayList<>();
        ExecutionEntity child = raiser;
        ExecutionEntity scope = raiser;
        while (scope != null) {
            String definitionId = scope.getProcessDefinitionId();
            Map<String, List<Event>> catching = findCatchingEventsForProcess(definitionId, errorCode);

            FlowElementsContainer container = scope == raiser ? null : containerOf(scope);
            if (container != null) {
                Set<String> left = leftHandlers(child, scope);
                List<Event> starts = container.getFlowElements()
                                              .stream()
                                              .filter(element -> element instanceof EventSubProcess && !left.contains(element.getId()))
                                              .map(handler -> catching.get(handler.getId() + "#" + definitionId))
                                              .filter(Objects::nonNull)
                                              .flatMap(List::stream)
                                              .toList();
                if (!starts.isEmpty()) {
                    return new Catcher(getCatchEventFromList(starts, scope), scope, child, endedInstances);
                }
            }

            // As in the engine: a listener runs before the boundary events of its element exist, or
            // after they are gone.
            boolean boundaryAsked = scope != raiser || raiser.getCurrentFlowableListener() == null;
            List<Event> boundaries = boundaryAsked ? catching.getOrDefault(scope.getActivityId() + "#" + definitionId, List.of())
                                                             .stream()
                                                             .filter(BoundaryEvent.class::isInstance)
                                                             .toList()
                    : List.of();
            if (!boundaries.isEmpty()) {
                // The boundary events of a multi-instance activity belong to all its instances together.
                ExecutionEntity attached = scope.getParentId() != null && scope.getParent()
                                                                               .isMultiInstanceRoot() ? scope.getParent() : scope;
                return new Catcher(getCatchEventFromList(boundaries, attached), attached, child, endedInstances);
            }

            child = scope;
            if (scope.getParentId() != null) {
                scope = scope.getParent();
            } else {
                if (scope.getSuperExecutionId() != null) {
                    endedInstances.add(scope);
                }
                scope = scope.getSuperExecution();
            }
        }
        return null;
    }

    /**
     * Whether a step is in an activity that another error of the same command leaves by a boundary
     * event. The engine ends that activity only when it gets to the boundary event, and until then goes
     * on with the other branches and instances in it. In BPMN they have ended, so their errors are not
     * raised any more.
     */
    private static boolean isInLeftScope(ExecutionEntity raiser) {
        Set<String> left = leftScopes();
        for (ExecutionEntity around = raiser; !left.isEmpty() && around != null; around =
                around.getParentId() == null ? around.getSuperExecution() : around.getParent()) {
            if (left.contains(around.getId())) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static Set<String> leftScopes() {
        CommandContext commandContext = CommandContextUtil.getCommandContext();
        if (commandContext.getAttribute(LEFT_SCOPES_ATTRIBUTE) == null) {
            commandContext.addAttribute(LEFT_SCOPES_ATTRIBUTE, new HashSet<String>());
        }
        return (Set<String>) commandContext.getAttribute(LEFT_SCOPES_ATTRIBUTE);
    }

    /**
     * The event subprocesses of a scope an error coming from one of its executions has left: those
     * around the execution's element, and - when it comes from one of them - those left before that one
     * started.
     *
     * @param child the execution right below the scope the error comes from
     * @param scope the execution of the scope
     * @return the ids of the event subprocesses
     */
    static Set<String> leftHandlers(ExecutionEntity child, ExecutionEntity scope) {
        Set<String> left = new LinkedHashSet<>();
        for (FlowElement element = child.getCurrentFlowElement(); element != null && !element.getId()
                                                                                             .equals(scope.getActivityId()); element =
                                                                                                     element.getSubProcess()) {
            if (element instanceof EventSubProcess) {
                left.add(element.getId());
            }
        }
        if (!left.isEmpty() && child.getVariableLocal(LEFT_HANDLERS_VARIABLE) instanceof String before) {
            left.addAll(Arrays.asList(before.split(",")));
        }
        return left;
    }

    /**
     * Notes on the execution of an event subprocess which others the error it caught had left. It ends
     * with the event subprocess, and leaves nothing in the history.
     *
     * @param handler the execution of the event subprocess
     * @param left the ids of the other event subprocesses
     */
    static void rememberLeftHandlers(ExecutionEntity handler, Set<String> left) {
        handler.setVariableLocal(LEFT_HANDLERS_VARIABLE, String.join(",", left));
        CommandContextUtil.getHistoryManager()
                          .recordVariableRemoved((VariableInstanceEntity) handler.getVariableInstanceLocal(LEFT_HANDLERS_VARIABLE));
    }

    /**
     * The event subprocesses of a scope are in this container. The execution around the instances of a
     * multi-instance subprocess has the same element as they have, but is no scope: each instance has
     * its own event subprocesses, and an error that has left them has left the instances together.
     */
    private static FlowElementsContainer containerOf(ExecutionEntity scope) {
        if (scope.isMultiInstanceRoot()) {
            return null;
        }
        if (scope.getCurrentFlowElement() instanceof SubProcess subProcess) {
            return subProcess;
        }
        return scope.isProcessInstanceType() ? ProcessDefinitionUtil.getProcess(scope.getProcessDefinitionId()) : null;
    }

    /** The execution at the call activity a step's process was called by, or null. */
    private static ExecutionEntity callerOf(ExecutionEntity step) {
        ExecutionEntity instance = step.getProcessInstance();
        return instance == null ? null : instance.getSuperExecution();
    }

    private static boolean isErrorHandler(EventSubProcess handler) {
        return handler.getFlowElements()
                      .stream()
                      .filter(StartEvent.class::isInstance)
                      .flatMap(start -> ((StartEvent) start).getEventDefinitions()
                                                            .stream())
                      .anyMatch(ErrorEventDefinition.class::isInstance);
    }

    /** Ends a called process instance an error leaves, as the engine does. */
    private static void endCalledInstance(ExecutionEntity instance, ExecutionEntity raiser, String errorCode) {
        ProcessEngineConfigurationImpl configuration = CommandContextUtil.getProcessEngineConfiguration();
        ExecutionEntityManager executions = configuration.getExecutionEntityManager();
        executions.deleteProcessInstanceExecutionEntity(instance.getId(), raiser.getCurrentActivityId(), "ERROR_EVENT " + errorCode, false,
                false, false);
        configuration.getEventDispatcher()
                     .dispatchEvent(FlowableEventBuilder.createEntityEvent(FlowableEngineEventType.PROCESS_COMPLETED_WITH_ERROR_END_EVENT,
                             instance), configuration.getEngineCfgKey());
    }

    static String processKey(DelegateExecution execution) {
        return StringUtils.substringBefore(execution.getProcessDefinitionId(), ":");
    }

    /** The error with what the catching event can read of it. */
    private static final class RaisedError extends BpmnErrorVariableContainer {

        RaisedError(BpmnError error, String tenantId) {
            super(error, tenantId);
        }

        RaisedError(String errorCode, Exception exception, String tenantId) {
            super(errorCode, exception, tenantId);
        }

        @Override
        protected String getErrorCode() {
            return super.getErrorCode();
        }
    }
}
