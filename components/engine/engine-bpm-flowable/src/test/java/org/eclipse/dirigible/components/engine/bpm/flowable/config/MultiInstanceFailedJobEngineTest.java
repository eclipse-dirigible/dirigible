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

import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.RAN;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.eachItem;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.path;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.service;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.task;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.FailingStep;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** An item of a parallel multi-instance step whose job fails (#9900). */
class MultiInstanceFailedJobEngineTest {

    private static final String EACH_THEN_AFTER =
            path(eachItem(service("each", FailingStep.class, "flowable:async=\"true\""), false) + task("after"), "each", "after");

    private static Map<String, Object> failing(String item) {
        return Map.of("names", List.of("a", "b", "c"), "failing", item);
    }

    /** Fails once an update of the engine keeps the item: the platform's factory can go then. */
    @Test
    void theVendorEngineGoesOnWithoutTheItem() {
        try (ShapeEngine engine = new ShapeEngine(false, configuration -> {
        })) {
            ProcessInstance instance = engine.start(EACH_THEN_AFTER, failing("a"));
            engine.runJobsOnce(instance);
            engine.runJobsOnce(instance);

            assertEquals(List.of("after"), engine.tasks(instance),
                    "the engine waits for a failed item: MultiInstanceFailedJobCommandFactory can go");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "b", "c"})
    void theProcessWaitsForTheItemUntilItSucceeds(String item) {
        try (ShapeEngine engine = platformEngine()) {
            ProcessInstance instance = engine.start(EACH_THEN_AFTER, failing(item));
            engine.runJobsOnce(instance);

            assertEquals(3, RAN.size(), RAN.toString());
            assertEquals(List.of(), engine.tasks(instance));
            engine.runJobsOnce(instance);
            assertEquals(List.of(), engine.tasks(instance));

            engine.engine()
                  .getRuntimeService()
                  .setVariable(instance.getId(), "failing", "none");
            engine.runJobsOnce(instance);

            assertEquals(3, RAN.stream()
                               .filter(("each-" + item)::equals)
                               .count(),
                    RAN.toString());
            assertEquals(5, RAN.size(), "the other items ran once: " + RAN);
            assertEquals(List.of("after"), engine.tasks(instance));
        }
    }

    @Test
    void aLastingFailureStaysWithItsJobAndCanBeRetried() {
        try (ShapeEngine engine = platformEngine()) {
            ProcessInstance instance = engine.start(EACH_THEN_AFTER, failing("b"));
            for (int attempt = 0; attempt < 3; attempt++) {
                engine.runJobsOnce(instance);
            }
            assertEquals(1, engine.deadLetterJobs(instance));
            assertEquals(List.of(), engine.tasks(instance));

            engine.engine()
                  .getRuntimeService()
                  .setVariable(instance.getId(), "failing", "none");
            Job dead = engine.engine()
                             .getManagementService()
                             .createDeadLetterJobQuery()
                             .singleResult();
            engine.engine()
                  .getManagementService()
                  .moveDeadLetterJobToExecutableJob(dead.getId(), 1);
            engine.runJobsOnce(instance);

            assertEquals(List.of("after"), engine.tasks(instance));
            engine.completeTask(instance, "after");
            assertFalse(engine.isOpen(instance));
        }
    }

    @Test
    void theRetryCycleOfTheStepApplies() {
        String step = "<serviceTask id=\"each\" flowable:async=\"true\" flowable:class=\"" + FailingStep.class.getName() + "\">"
                + "<extensionElements><flowable:failedJobRetryTimeCycle>R2/PT1H</flowable:failedJobRetryTimeCycle></extensionElements>"
                + "<multiInstanceLoopCharacteristics isSequential=\"false\" flowable:collection=\"${names}\" flowable:elementVariable=\"item\"/>"
                + "</serviceTask>";
        try (ShapeEngine engine = platformEngine()) {
            ProcessInstance instance = engine.start(path(step + task("after"), "each", "after"), failing("b"));
            engine.runJobsOnce(instance);
            assertEquals(0, engine.deadLetterJobs(instance));
            engine.runJobsOnce(instance);

            assertEquals(1, engine.deadLetterJobs(instance));
            assertEquals(List.of(), engine.tasks(instance));
        }
    }

    /** An item the earlier version marked inactive, retried by this one. */
    @Test
    void anItemThatFailedBeforeTheUpgradeIsWaitedForAfterItsNextAttempt() {
        try (ShapeEngine engine = platformEngine()) {
            ProcessInstance instance = engine.start(EACH_THEN_AFTER, failing("b"));
            Job job = engine.engine()
                            .getManagementService()
                            .createJobQuery()
                            .list()
                            .stream()
                            .filter(candidate -> "b".equals(engine.engine()
                                                                  .getRuntimeService()
                                                                  .getVariableLocal(candidate.getExecutionId(), "item")))
                            .findFirst()
                            .orElseThrow();
            engine.engine()
                  .getManagementService()
                  .executeCommand(context -> {
                      ExecutionEntity item = CommandContextUtil.getExecutionEntityManager(context)
                                                               .findById(job.getExecutionId());
                      item.setActive(false);
                      return null;
                  });
            assertThrows(FlowableException.class, () -> engine.engine()
                                                              .getManagementService()
                                                              .executeJob(job.getId()));
            engine.runJobsOnce(instance);

            assertEquals(List.of(), engine.tasks(instance));
        }
    }

    private static ShapeEngine platformEngine() {
        return new ShapeEngine(false, MultiInstanceFailedJobCommandFactory::register);
    }
}
