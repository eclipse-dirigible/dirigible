/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.util.List;

import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The {@code endOn:} of a user task (#9247), generated from the intent and run on a REAL Flowable
 * engine: the message the generated listener correlates withdraws the waiting task and the flow
 * continues at the entry's {@code next}, while a task completed by its person takes its own
 * {@code next} and leaves no subscription behind for a late event to act on.
 */
class UserTaskEndEngineTest {

    private static ProcessEngine engine;

    /** Records which path the flow took after the review. */
    public static class Outcome implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            execution.setVariable("outcome", execution.getCurrentActivityId());
        }
    }

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:user-task-end-test;DB_CLOSE_DELAY=1000");
        configuration.setAsyncExecutorActivate(true);
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .addString("Approval.bpmn20.xml",
                      UserTaskEndIntentTest.bpmn(UserTaskEndIntentTest.YAML.formatted(Outcome.class.getName(), Outcome.class.getName()),
                              "Approval"))
              .deploy();
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    void theEventWithdrawsTheWaitingTaskAndTheFlowContinuesAtItsNext() {
        RuntimeService runtime = engine.getRuntimeService();
        ProcessInstance instance = runtime.startProcessInstanceByKey("Approval");
        assertEquals(1, tasks(instance).size(), "the review waits for a person");

        // What the generated listener does: correlate the entry's message on this instance.
        Execution subscribed = runtime.createExecutionQuery()
                                      .processInstanceId(instance.getId())
                                      .messageEventSubscriptionName("ApprovalReviewEndOn1")
                                      .singleResult();
        runtime.messageEventReceived("ApprovalReviewEndOn1", subscribed.getId());

        assertEquals(0, tasks(instance).size(), "the overtaken task has left the Inbox");
        assertEquals("closeRequest", outcomeOf(instance));
    }

    @Test
    void aCompletedTaskTakesItsOwnNextAndNoLongerListens() {
        RuntimeService runtime = engine.getRuntimeService();
        ProcessInstance instance = runtime.startProcessInstanceByKey("Approval");

        engine.getTaskService()
              .complete(tasks(instance).get(0)
                                       .getId());

        assertEquals("approved", outcomeOf(instance));
        assertNull(runtime.createExecutionQuery()
                          .processInstanceId(instance.getId())
                          .messageEventSubscriptionName("ApprovalReviewEndOn1")
                          .singleResult(),
                "a completed task no longer subscribes - a late event finds nothing to end");
    }

    @Test
    void anEntryRoutedToEndFinishesTheInstance() {
        RuntimeService runtime = engine.getRuntimeService();
        ProcessInstance instance = runtime.startProcessInstanceByKey("Approval");
        Execution subscribed = runtime.createExecutionQuery()
                                      .processInstanceId(instance.getId())
                                      .messageEventSubscriptionName("ApprovalReviewEndOn2")
                                      .singleResult();

        runtime.messageEventReceived("ApprovalReviewEndOn2", subscribed.getId());

        assertNull(runtime.createProcessInstanceQuery()
                          .processInstanceId(instance.getId())
                          .singleResult(),
                "next: end ends the instance with the task");
    }

    private static List<Task> tasks(ProcessInstance instance) {
        TaskService tasks = engine.getTaskService();
        return tasks.createTaskQuery()
                    .processInstanceId(instance.getId())
                    .list();
    }

    /** The step the flow ran after the review, once the (asynchronous) step has run. */
    private static Object outcomeOf(ProcessInstance instance) {
        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> engine.getHistoryService()
                                  .createHistoricProcessInstanceQuery()
                                  .processInstanceId(instance.getId())
                                  .finished()
                                  .count() == 1);
        return engine.getHistoryService()
                     .createHistoricVariableInstanceQuery()
                     .processInstanceId(instance.getId())
                     .variableName("outcome")
                     .singleResult()
                     .getValue();
    }
}
