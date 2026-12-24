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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.quartz.JobExecutionContext;

/**
 * Every job, system or user, starts and ends on a worker thread without a language (#9693): a
 * client class a job runs may set one and not clear it.
 */
class ThreadLanguageJobListenerTest {

    private final ThreadLanguageJobListener listener = new ThreadLanguageJobListener();

    @AfterEach
    void clearThread() {
        ThreadLanguage.clear();
    }

    @Test
    void aLanguageOneJobLeavesDoesNotReachTheNextJobOnTheThread() {
        JobExecutionContext first = mock(JobExecutionContext.class);
        JobExecutionContext second = mock(JobExecutionContext.class);

        listener.jobToBeExecuted(first);
        ThreadLanguage.set("bg");
        listener.jobWasExecuted(first, null);

        assertThat(ThreadLanguage.get()).isEmpty();
        listener.jobToBeExecuted(second);
        assertThat(ThreadLanguage.get()).isEmpty();
    }

    @Test
    void aJobStartsWithoutALanguageTheThreadWasLeftWith() {
        ThreadLanguage.set("bg");

        listener.jobToBeExecuted(mock(JobExecutionContext.class));

        assertThat(ThreadLanguage.get()).isEmpty();
    }
}
