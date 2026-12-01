/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.jobs.service;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.artefact.BaseArtefactService;
import org.eclipse.dirigible.components.jobs.domain.Job;
import org.eclipse.dirigible.components.jobs.domain.JobParameter;
import org.eclipse.dirigible.components.jobs.email.JobEmailProcessor;
import org.eclipse.dirigible.components.jobs.handler.JobExecutionService;
import org.eclipse.dirigible.components.jobs.manager.JobsManager;
import org.eclipse.dirigible.components.jobs.repository.JobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Class JobService.
 */
@Service
@Transactional
public class JobService extends BaseArtefactService<Job, Long> {

    /** The job email processor. */
    private final JobEmailProcessor jobEmailProcessor;

    /** The jobs manager. */
    private final JobsManager jobsManager;

    /** Runs a job's handler and records the run - the same path the scheduled fire takes. */
    private final JobExecutionService jobExecutionService;

    /**
     * Instantiates a new job service.
     *
     * @param repository the repository
     * @param jobEmailProcessor the job email processor
     * @param jobsManager the jobs manager
     * @param jobExecutionService the job execution service
     */
    public JobService(JobRepository repository, JobEmailProcessor jobEmailProcessor, JobsManager jobsManager,
            JobExecutionService jobExecutionService) {
        super(repository);
        this.jobEmailProcessor = jobEmailProcessor;
        this.jobsManager = jobsManager;
        this.jobExecutionService = jobExecutionService;
    }

    /**
     * Find by name.
     *
     * @param name the name
     * @return the job
     */
    @Override
    @Transactional(readOnly = true)
    public Job findByName(String name) {
        String jobName = (name != null && name.startsWith("/")) ? name.substring(1) : name;
        return getRepo().findByName(jobName)
                        .orElseThrow(() -> new IllegalArgumentException("Job with name does not exist: " + jobName));
    }

    /**
     * Save.
     *
     * @param job the job
     * @return the job
     */
    @Override
    public Job save(Job job) {
        Job existing = null;
        try {
            existing = findByName(job.getName());
        } catch (Exception e) {
            // ignore if does not exist yet
        }
        if (existing != null) {
            if (existing.isEnabled() && !job.isEnabled()) {
                jobEmailProcessor.sendEmail(job, JobEmailProcessor.emailSubjectDisable, JobEmailProcessor.emailTemplateDisable,
                        JobEmailProcessor.EMAIL_TEMPLATE_DISABLE);
            } else if (!existing.isEnabled() && job.isEnabled()) {
                jobEmailProcessor.sendEmail(job, JobEmailProcessor.emailSubjectEnable, JobEmailProcessor.emailTemplateEnable,
                        JobEmailProcessor.EMAIL_TEMPLATE_ENABLE);
            }
        }
        return getRepo().saveAndFlush(job);
    }

    /**
     * Enable.
     *
     * @param name the name
     * @return the job
     * @throws Exception the exception
     */
    public Job enable(String name) throws Exception {
        Job job = findByName(name);
        job.setEnabled(true);
        jobsManager.scheduleJob(job);
        return getRepo().saveAndFlush(job);
    }

    /**
     * Disable.
     *
     * @param name the name
     * @return the job
     * @throws Exception the exception
     */
    public Job disable(String name) throws Exception {
        Job job = findByName(name);
        job.setEnabled(false);
        jobsManager.unscheduleJob(job.getName(), job.getGroup());
        return getRepo().saveAndFlush(job);
    }

    /**
     * Trigger a job now with the given parameters.
     *
     * <p>
     * A job body reads a parameter as a configuration value ({@code job.getParameter(name)} in the
     * JavaScript SDK, {@code Configurations.get(name)} in the Java one), so the parameters have to be
     * visible through {@link Configuration} while the handler runs - which is also where the execution
     * service takes the values a Java job method receives from. Two things bound what that costs
     * (dirigible #6729):
     *
     * <ul>
     * <li><b>Only the job's own declared parameters may be set.</b> The trigger is exposed over REST
     * and to user scripts, so an unbounded key space would let any caller who may trigger a job
     * transiently redefine any configuration key the platform reads. The {@code .job} artefact already
     * declares its parameters, so this is a check against data the platform owns.</li>
     * <li><b>The values are thread-scoped, not global.</b> They go into the thread configuration
     * introduced for tenant overrides (#6205) rather than the process-global RUNTIME layer, so a
     * trigger cannot change what a concurrent request - or another tenant - reads. The previous memento
     * over {@code Configuration.set} also permanently pinned the resolved value of every key it touched
     * into the RUNTIME layer; nothing is written outside this thread now.</li>
     * </ul>
     *
     * @param name the name
     * @param parametersMap the parameters, keyed by the declared parameter name
     * @return true, if successful
     * @throws IllegalArgumentException if the job does not exist
     * @throws Refusal 400 for a parameter the job does not declare was passed
     * @throws Exception the exception
     */
    // The run itself must not sit in this service's transaction: the execution log is written as the
    // run progresses, and a failing job would otherwise roll back the very FAILED entry that records
    // it. Each log write then gets its own transaction, exactly as on the scheduled path.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean trigger(String name, Map<String, String> parametersMap) throws Exception {
        Job job = findByName(name);
        Map<String, String> parameters = (parametersMap != null) ? parametersMap : Collections.emptyMap();
        assertDeclaredParameters(job, parameters);

        Map<String, String> outerConfiguration = Configuration.getThreadConfiguration();
        Map<String, String> jobConfiguration = new HashMap<>(outerConfiguration);
        jobConfiguration.putAll(parameters);
        Configuration.setThreadConfiguration(jobConfiguration);
        try {
            // Run it on the engine the job declares - the same dispatch the scheduled fire uses. A
            // client-Java job's handler is a class name, not a JavaScript path (dirigible #6305).
            // It goes through the execution service rather than the runner directly, so a manual run
            // leaves the same execution-log trail and last-run stamp a scheduled one does (#7075).
            jobExecutionService.executeJob(job.getName(), job.getHandler(), job.getEngine());
        } finally {
            Configuration.setThreadConfiguration(outerConfiguration);
        }

        return true;
    }

    /**
     * Rejects any parameter the job artefact does not declare.
     *
     * @param job the job being triggered
     * @param parameters the parameters supplied by the caller
     */
    private static void assertDeclaredParameters(Job job, Map<String, String> parameters) {
        List<JobParameter> declaredParameters = job.getParameters();
        Set<String> declared = (declaredParameters != null) ? declaredParameters.stream()
                                                                                .map(JobParameter::getName)
                                                                                .collect(Collectors.toSet())
                : Collections.emptySet();
        List<String> undeclared = parameters.keySet()
                                            .stream()
                                            .filter(key -> !declared.contains(key))
                                            .sorted()
                                            .toList();
        if (!undeclared.isEmpty()) {
            throw Refusal.badRequest("application-core:refusals.jobs.undeclaredParameters", "This job takes no parameter named {names}.",
                    "names", String.join(", ", undeclared))
                         .about("parameters");
        }
    }

}
