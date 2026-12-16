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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * A job fire starts without a thread language and leaves none on the pooled Quartz worker, however
 * it ends (#9375).
 */
class JobHandlerLanguageTest {

    private final JobExecutionService jobExecutionService = mock(JobExecutionService.class);

    private final JobExecutionContext context = mock(JobExecutionContext.class);

    private final JobHandler handler = new JobHandler();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void wire() throws Throwable {
        TenantContext tenantContext = mock(TenantContext.class);
        doAnswer(invocation -> invocation.<CallableResultAndException<?, ?>>getArgument(1)
                                         .call()).when(tenantContext)
                                                 .execute(any(Tenant.class), any());
        ReflectionTestUtils.setField(handler, "jobExecutionService", jobExecutionService);
        ReflectionTestUtils.setField(handler, "tenantContext", tenantContext);
        ReflectionTestUtils.setField(handler, "tenantConfigurationScope", mock(ObjectProvider.class));

        JobDataMap params = new JobDataMap();
        params.put(JobHandler.TENANT_PARAMETER, mock(Tenant.class));
        JobDetail detail = mock(JobDetail.class);
        when(detail.getJobDataMap()).thenReturn(params);
        when(context.getJobDetail()).thenReturn(detail);
    }

    @AfterEach
    void clear() {
        ThreadLanguage.clear();
    }

    @Test
    void a_language_the_fire_binds_ends_with_it() throws Exception {
        doAnswer(invocation -> {
            ThreadLanguage.set("bg");
            return null;
        }).when(jobExecutionService)
          .executeJob(context);

        handler.execute(context);

        assertThat(ThreadLanguage.get()).isEmpty();
    }

    @Test
    void a_language_ends_with_the_fire_that_failed() throws Exception {
        doAnswer(invocation -> {
            ThreadLanguage.set("bg");
            throw new IllegalStateException("failed before its finally");
        }).when(jobExecutionService)
          .executeJob(context);

        assertThatThrownBy(() -> handler.execute(context)).isInstanceOf(JobExecutionException.class);

        assertThat(ThreadLanguage.get()).isEmpty();
    }

    @Test
    void a_fire_does_not_inherit_a_language_bound_on_its_thread_before_it() throws Exception {
        ThreadLanguage.set("bg");
        AtomicReference<Optional<String>> seen = new AtomicReference<>();
        doAnswer(invocation -> {
            seen.set(ThreadLanguage.get());
            return null;
        }).when(jobExecutionService)
          .executeJob(context);

        handler.execute(context);

        assertThat(seen.get()).isEmpty();
        assertThat(ThreadLanguage.get()).isEmpty();
    }
}
