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

import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.eachItem;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.path;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.service;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.Step;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.service.impl.persistence.entity.JobEntity;
import org.junit.jupiter.api.Test;

/**
 * Exclusive steps of one instance that are ready at once run one after another, without a pause
 * (#9899).
 */
class StepsOneAfterAnotherEngineTest {

    private static final List<String> ITEMS = IntStream.range(0, 5)
                                                       .mapToObj(String::valueOf)
                                                       .toList();
    private static final String STEPS = path(eachItem(service("step", SlowStep.class, "flowable:async=\"true\""), false), "step");

    /** Half of the time after which the engine looks for waiting jobs by itself. */
    private static final Duration WITHOUT_A_PAUSE = Duration.ofSeconds(5);

    /** Takes a while, and counts how many of them run at once. */
    public static class SlowStep extends Step {

        static final AtomicInteger RUNNING = new AtomicInteger();
        static final AtomicInteger MOST = new AtomicInteger();

        @Override
        public void execute(DelegateExecution execution) {
            super.execute(execution);
            MOST.accumulateAndGet(RUNNING.incrementAndGet(), Math::max);
            try {
                Thread.sleep(100);
            } catch (InterruptedException ex) {
                Thread.currentThread()
                      .interrupt();
            } finally {
                RUNNING.decrementAndGet();
            }
        }
    }

    @Test
    void theNextStepStartsWhenTheOneBeforeItHasEnded() throws InterruptedException {
        SlowStep.MOST.set(0);
        try (ShapeEngine engine = new ShapeEngine(true, InstanceReleasingAsyncRunnable::register)) {
            ProcessInstance instance = engine.start(STEPS, Map.of("names", ITEMS));
            engine.awaitQuiet(WITHOUT_A_PAUSE);

            assertFalse(engine.isOpen(instance), "ran in time: " + ShapeEngine.RAN);
            assertEquals(ITEMS.stream()
                              .map(item -> "step-" + item)
                              .toList(),
                    ShapeEngine.RAN.stream()
                                   .sorted()
                                   .toList());
            assertEquals(1, SlowStep.MOST.get(), "steps of the instance that ran at once");
        }
    }

    /** A tenant that is being suspended gets its jobs back, and they are not tried again and again. */
    @Test
    void aStepThatMustNotRunIsNotStartedAgainAtOnce() throws InterruptedException {
        try (ShapeEngine engine = new ShapeEngine(true, InstanceReleasingAsyncRunnable::register)) {
            RunningSteps.of(engine.engine())
                        .pause("", Set.of());
            ProcessInstance instance = engine.start(STEPS, Map.of("names", ITEMS));
            Thread.sleep(1000);

            List<Integer> revisions = engine.engine()
                                            .getManagementService()
                                            .createJobQuery()
                                            .processInstanceId(instance.getId())
                                            .list()
                                            .stream()
                                            .map(job -> ((JobEntity) job).getRevision())
                                            .toList();
            assertEquals(List.of(), ShapeEngine.RAN);
            assertEquals(ITEMS.size(), revisions.size());
            assertTrue(revisions.stream()
                                .mapToInt(Integer::intValue)
                                .sum() < 50,
                    "times the jobs were written: " + revisions);
        }
    }
}
