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

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.engine.bpm.flowable.config.RowFlows;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.DelegateHelper;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The generated BPMN of a chain run once per row (#9891) on a REAL Flowable engine: the constructs
 * a chain shares with a parallel branch - a nested fork, a timed wait, a reminder that leaves its
 * task waiting - reach the end of every row, and the step after the rows runs once.
 */
class RowFlowEngineTest {

    private static final int ROWS = 3;

    private static final String ENTITIES = """
            name: rows
            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 200 }
              - name: Order
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: state, type: string, length: 20 }
                  - { name: rounds, type: integer }
              - name: OrderLine
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: integer }
                  - { name: outcome, type: string, length: 20 }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, composition: true, required: true }
            forms:
              - { name: SeeLine, forEntity: OrderLine, fields: [quantity], actions: [ok] }
              - { name: SeeOrder, forEntity: Order, fields: [state], actions: [ok] }
            processes:
            """;

    /** Everything a chain may hold beside plain steps, for each of the rows. */
    private static final String RICH_CHAIN =
            ENTITIES + """
                      - name: RichChain
                        trigger: { onCreate: Order }
                        steps:
                          - { name: lines, kind: forEach, args: { rows: OrderLine, step: both, next: finish } }
                          - { name: both, kind: parallel, args: { branches: [see, pause], next: size } }
                          - { name: see, kind: userTask, args: { assignee: keeper, form: SeeLine, timeout: { after: PT1S, then: nag }, next: join } }
                          - { name: nag, kind: serviceTask, args: { delegate: custom.Nag, next: join } }
                          - { name: pause, kind: wait, args: { after: PT1S, next: paused } }
                          - { name: paused, kind: serviceTask, args: { delegate: custom.Paused, next: join } }
                          - { name: size, kind: decision, args: { if: "quantity > 1", then: big, else: join } }
                          - { name: big, kind: userTask, args: { assignee: keeper, form: SeeLine, timeout: { after: PT1S, then: remind }, next: join } }
                          - { name: remind, kind: serviceTask, args: { delegate: custom.Remind, next: join } }
                          - { name: finish, kind: serviceTask, args: { setField: state, value: done, next: end } }
                    """;

    /** The step as a whole inside a parallel branch, beside a task of the document. */
    private static final String IN_A_BRANCH = ENTITIES + """
              - name: InABranch
                trigger: { onCreate: Order }
                steps:
                  - { name: both, kind: parallel, args: { branches: [lines, review], next: finish } }
                  - { name: lines, kind: forEach, args: { rows: OrderLine, step: reserve, next: join } }
                  - { name: reserve, kind: serviceTask, args: { setField: outcome, value: reserved, next: join } }
                  - { name: review, kind: userTask, args: { assignee: keeper, form: SeeOrder, next: join } }
                  - { name: finish, kind: serviceTask, args: { setField: state, value: done, next: end } }
            """;

    /** The step entered a second time: it reads its rows again and runs for each of them again. */
    private static final String TWICE = ENTITIES + """
              - name: Twice
                trigger: { onCreate: Order }
                steps:
                  - { name: lines, kind: forEach, args: { rows: OrderLine, step: reserve, next: count } }
                  - { name: reserve, kind: serviceTask, args: { setField: outcome, value: reserved, next: join } }
                  - { name: count, kind: serviceTask, args: { delegate: custom.Count, next: again } }
                  - { name: again, kind: decision, args: { if: "linesResult == 'complete' && rounds < 2", then: lines, else: finish } }
                  - { name: finish, kind: serviceTask, args: { setField: state, value: done, next: end } }
            """;

    private static ProcessEngine engine;

    /** Stands for the platform's {@code JavaTask} running the generated delegates and the authors'. */
    public static class GeneratedDelegates implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            String handler = String.valueOf(DelegateHelper.getFieldExpression(execution, "handler")
                                                          .getValue(execution));
            if (handler.endsWith("LinesRows")) {
                RowFlows.publish(execution, "lines", List.of(1, 2, 3));
            } else if (handler.endsWith("LinesRowOpen")) {
                int row = RowFlows.rowOf(execution, "lines")
                                  .intValue();
                Map<String, Object> record = new HashMap<>();
                record.put("Id", row);
                RowFlows.enter(execution, record, List.of("Quantity"));
                execution.setVariable("Quantity", row);
            }
        }
    }

    /** Stands for the author's delegate counting the rounds on the document. */
    public static class Rounds implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            execution.setVariable("Rounds", (Integer) execution.getVariable("Rounds") + 1);
        }
    }

    /** Stands for an author's delegate that has nothing to do. */
    public static class Nothing implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            // the test counts that it ran
        }
    }

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:row-flow-generated;DB_CLOSE_DELAY=1000;LOCK_TIMEOUT=10000");
        configuration.setBeans(Map.of("JavaTask", new GeneratedDelegates(), RowFlows.BEAN_NAME, new RowFlows()));
        configuration.setAsyncExecutorActivate(true);
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultTimerJobAcquireWaitTime(Duration.ofMillis(100));
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .addString("RichChain.bpmn20.xml", bpmn(RICH_CHAIN, "RichChain"))
              .addString("InABranch.bpmn20.xml", bpmn(IN_A_BRANCH, "InABranch"))
              .addString("Twice.bpmn20.xml", bpmn(TWICE, "Twice"))
              .deploy();
    }

    private static String bpmn(String yaml, String process) {
        return UserTaskEndIntentTest.bpmn(yaml, process)
                                    .replace("custom.Count", Rounds.class.getName())
                                    .replaceAll("custom\\.(Nag|Paused|Remind)",
                                            java.util.regex.Matcher.quoteReplacement(Nothing.class.getName()));
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    void aNestedForkATimedWaitAndAReminderReachTheEndOfEveryRow() {
        ProcessInstance instance = start("RichChain");
        // Both reminders fire before their tasks are answered: they run beside the row and do not end it.
        awaitRan(instance, "nag", ROWS);
        completeTasks(instance, "see", ROWS);
        awaitRan(instance, "remind", ROWS - 1);

        assertEquals(0, ran(instance).getOrDefault("finish", 0L), "two rows still wait for their second task");
        completeTasks(instance, "big", ROWS - 1);
        awaitEnd(instance);

        Map<String, Long> ran = ran(instance);
        assertEquals(ROWS, ran.get("paused"));
        assertEquals(ROWS, ran.get("linesDone"), "every row counts once, its reminders do not: " + ran);
        assertEquals(1, ran.get("finish"));
    }

    @Test
    void inAParallelBranchTheStepIsOneBranch() {
        ProcessInstance instance = start("InABranch");
        awaitRan(instance, "reserve", ROWS);
        completeTasks(instance, "review", 1);
        awaitEnd(instance);

        assertEquals(1, ran(instance).get("finish"));
    }

    @Test
    void enteredAgainItRunsForEveryRowAgain() {
        ProcessInstance instance = start("Twice");
        awaitEnd(instance);

        assertEquals(2 * ROWS, ran(instance).get("reserve"));
        assertEquals(1, ran(instance).get("finish"));
    }

    private static ProcessInstance start(String process) {
        return engine.getRuntimeService()
                     .startProcessInstanceByKey(process, Map.of("Id", 7, "Rounds", 0));
    }

    private static void completeTasks(ProcessInstance instance, String step, int count) {
        int[] completed = {0};
        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> {
                   for (Task task : engine.getTaskService()
                                          .createTaskQuery()
                                          .processInstanceId(instance.getId())
                                          .taskDefinitionKey(step)
                                          .list()) {
                       try {
                           engine.getTaskService()
                                 .complete(task.getId());
                           completed[0]++;
                       } catch (FlowableOptimisticLockingException concurrentJob) {
                           // a job of another row moved the instance meanwhile - the next poll completes it
                       }
                   }
                   return completed[0] == count;
               });
    }

    private static void awaitRan(ProcessInstance instance, String step, long times) {
        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> ran(instance).getOrDefault(step, 0L) == times);
    }

    private static void awaitEnd(ProcessInstance instance) {
        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> engine.getHistoryService()
                                  .createHistoricProcessInstanceQuery()
                                  .processInstanceId(instance.getId())
                                  .finished()
                                  .count() == 1);
    }

    /** How often each activity of the instance has completed. */
    private static Map<String, Long> ran(ProcessInstance instance) {
        return engine.getHistoryService()
                     .createHistoricActivityInstanceQuery()
                     .processInstanceId(instance.getId())
                     .finished()
                     .list()
                     .stream()
                     .collect(Collectors.groupingBy(activity -> activity.getActivityId(), TreeMap::new, Collectors.counting()));
    }
}
