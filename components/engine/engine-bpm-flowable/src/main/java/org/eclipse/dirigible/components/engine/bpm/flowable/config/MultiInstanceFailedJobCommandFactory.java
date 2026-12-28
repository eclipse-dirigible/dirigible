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

import org.flowable.common.engine.impl.interceptor.Command;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.engine.impl.jobexecutor.AsyncContinuationJobHandler;
import org.flowable.engine.impl.jobexecutor.DefaultFailedJobCommandFactory;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.job.service.impl.persistence.entity.JobEntity;

/**
 * Keeps an item of a multi-instance step open while its failed job waits for the next attempt, or
 * for an operator (#9900).
 *
 * <p>
 * The engine marks the execution of every failed job inactive, and a parallel multi-instance step
 * counts its inactive items as completed. The step went on without the failed item, and removed its
 * job.
 */
final class MultiInstanceFailedJobCommandFactory extends DefaultFailedJobCommandFactory {

    private MultiInstanceFailedJobCommandFactory() {}

    static void register(ProcessEngineConfigurationImpl configuration) {
        configuration.setFailedJobCommandFactory(new MultiInstanceFailedJobCommandFactory());
    }

    @Override
    public Command<Object> getCommand(String jobId, Throwable exception) {
        Command<Object> failedJob = super.getCommand(jobId, exception);
        return commandContext -> {
            ExecutionEntity item = findOpenItem(commandContext, jobId);
            Object result = failedJob.execute(commandContext);
            if (item != null) {
                item.setActive(true);
            }
            return result;
        };
    }

    /**
     * The item the job belongs to, when it is not completed. An item an earlier version of the platform
     * marked inactive is told by its job: only an item that has not run yet has one that starts it.
     */
    private static ExecutionEntity findOpenItem(CommandContext commandContext, String jobId) {
        ProcessEngineConfigurationImpl configuration = CommandContextUtil.getProcessEngineConfiguration(commandContext);
        JobEntity job = configuration.getJobServiceConfiguration()
                                     .getJobService()
                                     .findJobById(jobId);
        if (job == null || job.getExecutionId() == null) {
            return null;
        }
        ExecutionEntity execution = configuration.getExecutionEntityManager()
                                                 .findById(job.getExecutionId());
        if (execution == null || execution.getParent() == null || !execution.getParent()
                                                                            .isMultiInstanceRoot()) {
            return null;
        }
        return execution.isActive() || AsyncContinuationJobHandler.TYPE.equals(job.getJobHandlerType()) ? execution : null;
    }
}
