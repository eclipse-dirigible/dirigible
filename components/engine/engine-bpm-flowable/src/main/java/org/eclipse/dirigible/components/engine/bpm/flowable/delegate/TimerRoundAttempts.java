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
import java.util.List;

import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.job.service.JobProcessor;
import org.flowable.job.service.JobProcessorContext;
import org.flowable.job.service.impl.persistence.entity.TimerJobEntity;

/**
 * Gives each round of a repeating timer all its attempts (#9902).
 *
 * <p>
 * The engine schedules the next round as a copy of the one that runs, with the attempts that one
 * has left. A round that failed once and then succeeded cost all later rounds an attempt, so a
 * timer that ran for months stopped at its third failure.
 *
 * <p>
 * Only a job that is being scheduled passes here. A failed attempt, a suspension and a resumption
 * move a job between the engine's tables without asking a processor, so the attempts within a round
 * are counted as before.
 */
public final class TimerRoundAttempts implements JobProcessor {

    private final ProcessEngineConfigurationImpl configuration;

    private TimerRoundAttempts(ProcessEngineConfigurationImpl configuration) {
        this.configuration = configuration;
    }

    /**
     * Registers the processor on an engine configuration, keeping any processors already registered.
     *
     * @param configuration the engine configuration, before the engine is built
     */
    public static void register(ProcessEngineConfigurationImpl configuration) {
        List<JobProcessor> processors =
                configuration.getJobProcessors() == null ? new ArrayList<>() : new ArrayList<>(configuration.getJobProcessors());
        processors.add(new TimerRoundAttempts(configuration));
        configuration.setJobProcessors(processors);
    }

    @Override
    public void process(JobProcessorContext context) {
        if (context.isInPhase(JobProcessorContext.Phase.BEFORE_CREATE) && context.getJobEntity() instanceof TimerJobEntity round
                && round.getRepeat() != null) {
            round.setRetries(configuration.getAsyncExecutorNumberOfRetries());
        }
    }
}
