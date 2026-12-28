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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.flowable.bpmn.model.EventSubProcess;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.delegate.event.AbstractFlowableEventListener;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.api.delegate.event.FlowableEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEventListener;
import org.flowable.common.engine.impl.AbstractEngineConfiguration;
import org.flowable.common.engine.impl.agenda.AgendaOperationRunner;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.delegate.event.FlowableErrorEvent;
import org.flowable.engine.impl.agenda.AbstractOperation;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.impl.util.ProcessDefinitionUtil;

/**
 * Fails a step once when the engine is about to let an error event subprocess catch an error that
 * comes from it (#9901), which it would do again and again without end: its own error, or one of
 * another event subprocess of the scope that caught its error. The errors
 * {@link HandlerErrorPropagation} sees go to the scope around instead; this stops the ones it does
 * not see: of an execution or task listener, of a multi-instance step, of an HTTP task.
 *
 * <p>
 * Every error an event subprocess catches passes here, whoever looked for the catching event. An
 * event subprocess started by an error is told which others of its scope that error had left
 * ({@link HandlerErrorPropagation#rememberLeftHandlers}), and is refused when it is one of them. So
 * a chain of event subprocesses that raise each other's errors is never longer than their number,
 * also when some of its steps are asynchronous.
 *
 * <p>
 * The engine's event names who catches but not who raises. That is the execution of the operation
 * the engine performs, so this also runs the operations.
 */
public final class SelfCaughtErrorGuard extends AbstractFlowableEventListener implements AgendaOperationRunner {

    /** The attribute of a command with the {@link Step} that runs. */
    private static final String STEP_ATTRIBUTE = SelfCaughtErrorGuard.class.getName() + ".step";

    private final AgendaOperationRunner runner;

    /**
     * An operation of the engine.
     *
     * @param operation the operation
     * @param started the event subprocesses its errors start
     */
    private record Step(AbstractOperation operation, List<StartedHandler> started) {
    }

    /**
     * An event subprocess the engine starts for an error, right after it has announced it.
     *
     * @param handler the event subprocess
     * @param scope the execution of its scope
     * @param before the executions below the scope before it starts
     * @param left the ids of the event subprocesses of the scope the error had left
     */
    private record StartedHandler(EventSubProcess handler, ExecutionEntity scope, List<ExecutionEntity> before, Set<String> left) {

        void remember() {
            scope.getExecutions()
                 .stream()
                 .filter(execution -> !before.contains(execution) && handler.getId()
                                                                            .equals(execution.getActivityId()))
                 .findFirst()
                 .ifPresent(execution -> HandlerErrorPropagation.rememberLeftHandlers(execution, left));
        }
    }

    private SelfCaughtErrorGuard(AgendaOperationRunner runner) {
        this.runner = runner;
    }

    /**
     * Registers the guard on an engine configuration, keeping any typed listeners and the operation
     * runner already registered.
     *
     * @param configuration the engine configuration, before the engine is built
     */
    public static void register(AbstractEngineConfiguration configuration) {
        SelfCaughtErrorGuard guard = new SelfCaughtErrorGuard(configuration.getAgendaOperationRunner());
        configuration.setAgendaOperationRunner(guard);
        Map<String, List<FlowableEventListener>> typed =
                configuration.getTypedEventListeners() == null ? new HashMap<>() : new HashMap<>(configuration.getTypedEventListeners());
        List<FlowableEventListener> listeners =
                new ArrayList<>(typed.getOrDefault(FlowableEngineEventType.ACTIVITY_ERROR_RECEIVED.name(), List.of()));
        listeners.add(guard);
        typed.put(FlowableEngineEventType.ACTIVITY_ERROR_RECEIVED.name(), listeners);
        configuration.setTypedEventListeners(typed);
    }

    @Override
    public void executeOperation(CommandContext commandContext, Runnable runnable) {
        if (!(runnable instanceof AbstractOperation operation)) {
            runner.executeOperation(commandContext, runnable);
            return;
        }
        Object outer = commandContext.getAttribute(STEP_ATTRIBUTE);
        Step step = new Step(operation, new ArrayList<>());
        commandContext.addAttribute(STEP_ATTRIBUTE, step);
        try {
            runner.executeOperation(commandContext, runnable);
        } finally {
            commandContext.addAttribute(STEP_ATTRIBUTE, outer);
        }
        step.started()
            .forEach(StartedHandler::remember);
    }

    @Override
    public void onEvent(FlowableEvent event) {
        if (!(event instanceof FlowableErrorEvent caught)) {
            return;
        }
        ExecutionEntity scope = CommandContextUtil.getExecutionEntityManager()
                                                  .findById(caught.getExecutionId());
        FlowElement start = scope == null ? null
                : ProcessDefinitionUtil.getProcess(scope.getProcessDefinitionId())
                                       .getFlowElement(caught.getActivityId(), true);
        // A boundary event may be inside an event subprocess as well, but does not start it.
        if (!(start instanceof StartEvent) || !(start.getSubProcess() instanceof EventSubProcess handler)) {
            return;
        }
        Step step = (Step) CommandContextUtil.getCommandContext()
                                             .getAttribute(STEP_ATTRIBUTE);
        ExecutionEntity child = step == null ? null
                : childOnTheWay(step.operation()
                                    .getExecution(),
                        scope);
        Set<String> left = child == null ? Set.of() : HandlerErrorPropagation.leftHandlers(child, scope);
        // The engine takes the execution of the event subprocess itself for its scope, too.
        if (handler.getId()
                   .equals(scope.getActivityId())
                || left.contains(handler.getId())) {
            throw new FlowableException("Event subprocess [" + handler.getId() + "] of process ["
                    + HandlerErrorPropagation.processKey(scope) + "] would catch the error [" + caught.getErrorCode()
                    + "] that it raised itself, or that another event subprocess raised after catching its error. It was raised in a"
                    + " listener, a multi-instance step or a task of the engine's own. Such an error does not reach the scope around"
                    + " the event subprocess: raise it in a step or an error end event");
        }
        if (!left.isEmpty()) {
            step.started()
                .add(new StartedHandler(handler, scope, List.copyOf(scope.getExecutions()), left));
        }
    }

    /** The execution right below a scope on the way from an execution to it, or null. */
    private static ExecutionEntity childOnTheWay(ExecutionEntity execution, ExecutionEntity scope) {
        for (ExecutionEntity child = execution; child != null;) {
            ExecutionEntity around = child.getParentId() == null ? child.getSuperExecution() : child.getParent();
            if (around != null && around.getId()
                                        .equals(scope.getId())) {
                return child;
            }
            child = around;
        }
        return null;
    }

    /** The failure must reach the step, so that its transaction is rolled back. */
    @Override
    public boolean isFailOnException() {
        return true;
    }
}
