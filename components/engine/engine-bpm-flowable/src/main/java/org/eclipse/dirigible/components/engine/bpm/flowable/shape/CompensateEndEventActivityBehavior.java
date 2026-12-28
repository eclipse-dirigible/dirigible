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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.flowable.bpmn.model.Activity;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.common.engine.impl.agenda.AbstractAgenda;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.impl.agenda.AbstractOperation;
import org.flowable.engine.impl.bpmn.behavior.FlowNodeActivityBehavior;
import org.flowable.engine.impl.bpmn.helper.ScopeUtil;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.eventsubscription.service.EventSubscriptionService;
import org.flowable.eventsubscription.service.impl.persistence.entity.CompensateEventSubscriptionEntity;

/**
 * Undoes the completed ones of the given activities, as the engine's own intermediate compensation
 * event does, and ends the path. Two things differ from that event:
 * <ul>
 * <li><b>Only what was completed in the scope of the end event is undone.</b> The engine's event
 * looks for the activities in the whole instance, so an item of a multi-instance subprocess would
 * undo the work of the other items.</li>
 * <li><b>The path ends after the handlers</b> that run in the same transaction. A subprocess that
 * is undone has an execution of its own until its last handler is done. A path that ends before
 * that does not end the instance, and nothing is left afterwards that would.</li>
 * </ul>
 */
class CompensateEndEventActivityBehavior extends FlowNodeActivityBehavior {

    private static final long serialVersionUID = 1L;

    /** Shared by every execution of the definition, and only read. */
    private final List<Activity> activities;

    CompensateEndEventActivityBehavior(List<Activity> activities) {
        this.activities = List.copyOf(activities);
    }

    @Override
    public void execute(DelegateExecution execution) {
        List<CompensateEventSubscriptionEntity> subscriptions = findSubscriptions((ExecutionEntity) execution);
        if (subscriptions.isEmpty()) {
            leave(execution);
            return;
        }
        ScopeUtil.throwCompensationEvent(subscriptions, execution, false);
        CommandContext commandContext = CommandContextUtil.getCommandContext();
        CommandContextUtil.getAgenda(commandContext)
                          .planOperation(new EndAfterTheHandlers(commandContext, (ExecutionEntity) execution));
    }

    private List<CompensateEventSubscriptionEntity> findSubscriptions(ExecutionEntity endEvent) {
        EventSubscriptionService subscriptionService = CommandContextUtil.getProcessEngineConfiguration()
                                                                         .getEventSubscriptionServiceConfiguration()
                                                                         .getEventSubscriptionService();
        List<CompensateEventSubscriptionEntity> subscriptions = new ArrayList<>();
        for (Activity activity : activities) {
            Set<String> scopeIds = scopesThatKeep(activity, endEvent);
            subscriptionService.findCompensateEventSubscriptionsByProcessInstanceIdAndActivityId(endEvent.getProcessInstanceId(),
                    activity.getId())
                               .stream()
                               .filter(subscription -> scopeIds.contains(subscription.getExecutionId()))
                               .forEach(subscriptions::add);
        }
        return subscriptions;
    }

    /**
     * The executions at which the engine keeps that the activity was completed, as far as they belong
     * to the end event. For a subprocess it is always the process instance
     * ({@link BpmnShapes#compensatedAtEnd} leaves out those it cannot tell apart there). For any other
     * activity it is the execution of the subprocess the activity is in, and what is kept of that one
     * after it has been completed.
     */
    private static Set<String> scopesThatKeep(Activity activity, ExecutionEntity endEvent) {
        SubProcess container = activity.getSubProcess();
        if (activity instanceof SubProcess || container == null) {
            return Set.of(endEvent.getProcessInstanceId());
        }
        for (ExecutionEntity scope = endEvent.getParent(); scope != null; scope = scope.getParent()) {
            if (container.getId()
                         .equals(scope.getActivityId())) {
                return Set.of(scope.getId());
            }
        }
        Set<String> completed = new HashSet<>();
        for (ExecutionEntity scope : CommandContextUtil.getExecutionEntityManager()
                                                       .findChildExecutionsByParentExecutionId(endEvent.getProcessInstanceId())) {
            if (scope.isEventScope() && container.getId()
                                                 .equals(scope.getActivityId())) {
                completed.add(scope.getId());
            }
        }
        return completed;
    }

    /**
     * Ends the path once nothing else is left to do in the transaction. Several of these may wait at
     * once; they do not wait for each other.
     */
    private static final class EndAfterTheHandlers extends AbstractOperation {

        EndAfterTheHandlers(CommandContext commandContext, ExecutionEntity execution) {
            super(commandContext, execution);
        }

        @Override
        public void run() {
            boolean busy = ((AbstractAgenda) agenda).getOperations()
                                                    .stream()
                                                    .anyMatch(operation -> !(operation instanceof EndAfterTheHandlers));
            if (busy) {
                agenda.planOperation(this);
            } else {
                agenda.planTakeOutgoingSequenceFlowsOperation(execution, true);
            }
        }
    }
}
