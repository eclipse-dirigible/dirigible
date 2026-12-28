/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.config;

import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.persistence.entity.ExecutionEntityImpl;
import org.flowable.engine.impl.persistence.entity.ExecutionEntityManager;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.impl.util.JobUtil;
import org.flowable.job.service.JobHandler;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.persistence.entity.JobEntity;
import org.flowable.variable.api.delegate.VariableScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ends the flow a step runs for one row ({@link RowFlows}), because the row was deleted: whatever
 * the flow waits at - a task, a timer, a failed job - is dropped, and the row's execution goes to
 * the end of the flow, which ends the step when it was the last one.
 *
 * <p>
 * A job, exclusive like every other step of the instance: a row ending at the same moment as
 * another one, or while a step of its own flow runs, would be decided on a state the other is
 * changing. The engine's own command for removing one execution of a multi-instance activity does
 * not end a parallel one whose last execution it removed, so it would leave the process waiting for
 * nobody.
 */
final class RowWithdrawalJobHandler implements JobHandler {

    /** The job handler type. */
    static final String TYPE = "dirigible-row-withdrawal";

    private static final Logger LOGGER = LoggerFactory.getLogger(RowWithdrawalJobHandler.class);

    /**
     * Schedules the end of a row's flow, to run once the current transaction has committed. When the
     * instance is suspended, the job joins those the engine set aside with it and comes back with them:
     * run meanwhile, it would move the process on, and the engine cannot resume an instance that has.
     *
     * <p>
     * The command has to hold the instance ({@link ProcessInstanceRows#hold}) before it reads anything
     * of it, or a suspension that commits at the same moment is missed. Holding it does not change its
     * revision, so for a suspended instance that is done here: a resume that has read the jobs to bring
     * back before this one was there then loses, and has to be repeated as {@link BpmTenantSuspension}
     * does. It would leave the job behind otherwise.
     *
     * @param row the row's execution, the one carrying the element of the multi-instance subprocess
     * @param commandContext the current command
     */
    static void schedule(ExecutionEntity row, CommandContext commandContext) {
        ProcessEngineConfigurationImpl configuration = CommandContextUtil.getProcessEngineConfiguration(commandContext);
        // On the instance, not on the row: the job outlives the executions it ends.
        JobEntity job = JobUtil.createJob(row.getProcessInstance(), row.getCurrentFlowElement(), TYPE, configuration);
        job.setJobHandlerConfiguration(row.getId());
        JobServiceConfiguration jobs = configuration.getJobServiceConfiguration();
        jobs.getJobService()
            .createAsyncJob(job, true);
        if (row.getProcessInstance()
               .isSuspended()) {
            jobs.getSuspendedJobEntityManager()
                .insert(jobs.getJobManager()
                            .createSuspendedJobFromOtherJob(job));
            ((ExecutionEntityImpl) row.getProcessInstance()).forceUpdate();
        } else {
            jobs.getJobService()
                .scheduleAsyncJob(job);
        }
    }

    @Override
    public String getType() {
        return TYPE;
    }

    @Override
    public void execute(JobEntity job, String rowExecutionId, VariableScope variableScope, CommandContext commandContext) {
        ExecutionEntityManager executions = CommandContextUtil.getExecutionEntityManager(commandContext);
        ExecutionEntity row = executions.findById(rowExecutionId);
        // The engine keeps the execution of a row whose flow has ended until the whole step ends, without
        // children. Ending it again would count the row twice and end the step for the rows still open.
        if (row == null || row.isEnded() || row.isDeleted() || executions.findChildExecutionsByParentExecutionId(rowExecutionId)
                                                                         .isEmpty()) {
            LOGGER.debug("The flow of a deleted row of process instance [{}] ended before it was withdrawn", job.getProcessInstanceId());
            return;
        }
        EndEvent end = ((SubProcess) row.getCurrentFlowElement()).getFlowElements()
                                                                 .stream()
                                                                 .filter(EndEvent.class::isInstance)
                                                                 .map(EndEvent.class::cast)
                                                                 .findFirst()
                                                                 .orElseThrow();
        executions.deleteChildExecutions(row, "The row was deleted", true);
        ExecutionEntity leaving = executions.createChildExecution(row);
        leaving.setCurrentFlowElement(end);
        CommandContextUtil.getAgenda(commandContext)
                          .planContinueProcessOperation(leaving);
    }
}
