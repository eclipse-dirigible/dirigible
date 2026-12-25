/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.jobs.config;

import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobListener;
import org.springframework.stereotype.Component;

/**
 * Leaves every job's worker thread without a language, before the job and after it (#9693) - system
 * jobs and user jobs alike. A client class reached from a job (a tenant-member consumer of
 * {@code TenantProvisioningJob}, a user job's handler) may set a language through the deprecated
 * {@code User.setLanguage} and not clear it, or throw before it does; the pooled thread would then
 * carry it into the next job, whose texts and multilingual reads would be in it. A job serves no
 * person, so it starts with no language.
 */
@Component
class ThreadLanguageJobListener implements JobListener {

    @Override
    public String getName() {
        return ThreadLanguageJobListener.class.getName();
    }

    @Override
    public void jobToBeExecuted(JobExecutionContext context) {
        ThreadLanguage.clear();
    }

    @Override
    public void jobExecutionVetoed(JobExecutionContext context) {
        ThreadLanguage.clear();
    }

    @Override
    public void jobWasExecuted(JobExecutionContext context, JobExecutionException jobException) {
        ThreadLanguage.clear();
    }
}
