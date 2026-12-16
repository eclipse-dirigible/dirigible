/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.jobs.handler;

import java.util.Map;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantConfigurationScope;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.tracing.TaskState;
import org.eclipse.dirigible.components.tracing.TaskStateUtil;
import org.eclipse.dirigible.components.tracing.TaskType;
import org.eclipse.dirigible.components.tracing.TracingFacade;
import org.quartz.Job;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The built-in scripting service job handler.
 */
public class JobHandler implements Job {

    /** The Constant TENANT_PARAMETER. */
    public static final String TENANT_PARAMETER = "tenant-id";

    /** The job execution service. */
    @Autowired
    private JobExecutionService jobExecutionService;

    /** The tenant context. */
    @Autowired
    private TenantContext tenantContext;

    /** The tenant configuration overrides - there wherever the tenant configuration module is. */
    @Autowired
    private ObjectProvider<TenantConfigurationScope> tenantConfigurationScope;

    /**
     * Execute.
     *
     * @param context the context
     * @throws JobExecutionException the job execution exception
     */
    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
        // A fire is not a request, so no filter ends the language its code binds to the pooled Quartz
        // worker (User.setLanguage without clearLanguage, or a throw before its finally): the fire
        // starts without one and leaves none, or the next job on the thread reads its multilingual
        // rows and resolves its messages in that language (#9375).
        ThreadLanguage.clear();
        try {
            fire(context);
        } finally {
            ThreadLanguage.clear();
        }
    }

    private void fire(JobExecutionContext context) throws JobExecutionException {
        JobDataMap params = context.getJobDetail()
                                   .getJobDataMap();
        Tenant tenant = (Tenant) params.get(TENANT_PARAMETER);
        if (tenant == null) {
            throw new MissingTenantException(
                    "Missing tenant parameter with key [" + TENANT_PARAMETER + "] for job with details: " + context.getJobDetail());
        }

        TaskState taskState = null;
        if (TracingFacade.isTracingEnabled()) {
            Map<String, String> input = TaskStateUtil.getVariables(context.getMergedJobDataMap()
                                                                          .getWrappedMap());
            taskState = TracingFacade.taskStarted(TaskType.JOB, context.getFireInstanceId(), "execution", input);
            taskState.setDefinition(context.getJobDetail()
                                           .getKey()
                                           .getGroup()
                    + ":" + context.getJobDetail()
                                   .getKey()
                                   .getName());
            taskState.setTenant(tenant.getId());

        }
        try {
            // A fire is not a request: the tenant's configuration overrides (the sender of a job's
            // notify mail, the base URL of its links) are loaded here, or the job reads the instance's.
            tenantContext.execute(tenant, () -> withTenantOverrides(() -> {
                jobExecutionService.executeJob(context);
                return null;
            }));

            if (TracingFacade.isTracingEnabled()) {
                Map<String, String> output = TaskStateUtil.getVariables(context.getMergedJobDataMap()
                                                                               .getWrappedMap());
                TracingFacade.taskSuccessful(taskState, output);
            }
        } catch (RuntimeException ex) {
            if (TracingFacade.isTracingEnabled()) {
                Map<String, String> output = TaskStateUtil.getVariables(context.getMergedJobDataMap()
                                                                               .getWrappedMap());
                TracingFacade.taskFailed(taskState, output, ex.getMessage());
            }
            throw new JobExecutionException("Failed to execute job with details " + context.getJobDetail(), ex);
        }
    }

    private <Result, Exc extends Throwable> Result withTenantOverrides(CallableResultAndException<Result, Exc> work) throws Exc {
        TenantConfigurationScope scope = tenantConfigurationScope.getIfAvailable();
        return scope == null ? work.call() : scope.executeWithTenantOverrides(work);
    }

}
