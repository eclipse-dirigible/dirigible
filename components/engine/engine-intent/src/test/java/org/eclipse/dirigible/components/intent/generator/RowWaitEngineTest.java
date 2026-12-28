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
import org.eclipse.dirigible.components.engine.bpm.flowable.config.RowWaitAnswers;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.RowWaits;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.EarlyMessages;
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
 * The generated BPMN of a wait per row (#9891) on a REAL Flowable engine: the reminder runs beside
 * the waiting, the deadline ends it, and the step after it runs once - on the main path, in a
 * parallel branch and entered twice.
 */
class RowWaitEngineTest {

    private static final int ROWS = 3;

    private static final String ENTITIES = """
            name: asks
            entities:
              - name: Request
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: due, type: timestamp }
                  - { name: rounds, type: integer }
                  - { name: state, type: string, length: 20 }
              - name: Invited
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: supplier, type: string, length: 20 }
                  - { name: urgent, type: integer }
                relations:
                  - { name: Request, kind: manyToOne, to: Request, composition: true, required: true }
              - name: Quote
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: supplier, type: string, length: 20 }
                relations:
                  - { name: Request, kind: manyToOne, to: Request }
            forms:
              - { name: SeeInvited, forEntity: Invited, fields: [supplier], actions: [ok] }
              - { name: SeeRequest, forEntity: Request, fields: [state], actions: [ok] }
            processes:
            """;

    private static final String ASK = "forEach: Invited, onCreate: Quote, via: Request, match: { supplier: supplier }, completeWhen: ";

    /** A reminder with everything a chain may hold: a fork, a timed wait, a decision and a task. */
    private static final String REMINDED = ENTITIES + """
              - name: Reminded
                trigger: { onCreate: Request }
                steps:
                  - { name: quotes, kind: wait, args: { ${ASK} all, timeout: { after: PT1S, then: both }, next: finish } }
                  - { name: both, kind: parallel, args: { branches: [call, pause], next: size } }
                  - { name: call, kind: userTask, args: { assignee: buyer, form: SeeInvited, next: join } }
                  - { name: pause, kind: wait, args: { after: PT1S, next: paused } }
                  - { name: paused, kind: serviceTask, args: { delegate: custom.Paused, next: join } }
                  - { name: size, kind: decision, args: { if: "urgent > 1", then: remind, else: join } }
                  - { name: remind, kind: serviceTask, args: { delegate: custom.Remind, next: join } }
                  - { name: finish, kind: serviceTask, args: { setField: state, value: done, next: end } }
            """.replace("${ASK}", ASK);

    private static final String EXPIRING = ENTITIES + """
              - name: Expiring
                trigger: { onCreate: Request }
                steps:
                  - { name: quotes, kind: wait, args: { ${ASK} all, expire: { until: due, then: late }, next: finish } }
                  - { name: finish, kind: serviceTask, args: { setField: state, value: done, next: end } }
                  - { name: late, kind: serviceTask, args: { setField: state, value: late, next: end } }
            """.replace("${ASK}", ASK);

    private static final String IN_A_BRANCH = ENTITIES + """
              - name: InABranch
                trigger: { onCreate: Request }
                steps:
                  - { name: both, kind: parallel, args: { branches: [quotes, review], next: finish } }
                  - { name: quotes, kind: wait, args: { ${ASK} { count: 2 }, timeout: { after: PT1S, then: remind }, next: join } }
                  - { name: remind, kind: serviceTask, args: { delegate: custom.Remind, next: join } }
                  - { name: review, kind: userTask, args: { assignee: buyer, form: SeeRequest, next: join } }
                  - { name: finish, kind: serviceTask, args: { setField: state, value: done, next: end } }
            """.replace("${ASK}", ASK);

    private static final String TWICE = ENTITIES + """
              - name: Twice
                trigger: { onCreate: Request }
                steps:
                  - { name: quotes, kind: wait, args: { ${ASK} any, next: count } }
                  - { name: count, kind: serviceTask, args: { delegate: custom.Count, next: again } }
                  - { name: again, kind: decision, args: { if: "quotesResult == 'complete' && rounds < 2", then: quotes, else: finish } }
                  - { name: finish, kind: serviceTask, args: { setField: state, value: done, next: end } }
            """.replace("${ASK}", ASK);

    private static ProcessEngine engine;

    /** Stands for the platform's {@code JavaTask} running the generated delegates and the authors'. */
    public static class GeneratedDelegates implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            String handler = String.valueOf(DelegateHelper.getFieldExpression(execution, "handler")
                                                          .getValue(execution));
            if (handler.endsWith("QuotesRows")) {
                RowWaits.publish(execution, "quotes", new TreeMap<>(Map.of(1, "a", 2, "b", 3, "c")));
            } else if (handler.endsWith("QuotesRowOpen")) {
                Integer row = RowFlows.rowOf(execution, "quotes")
                                      .intValue();
                Map<String, Object> record = new HashMap<>();
                record.put("Id", row);
                RowFlows.enter(execution, record, List.of("Urgent"));
                execution.setVariable("Urgent", row);
            } else if (handler.contains("Expire")) {
                execution.setVariable(expireVariable(), java.util.Date.from(java.time.Instant.now()
                                                                                             .plusSeconds(3)));
            }
        }
    }

    private static String expireVariable() {
        return ProcessTimerSupport.timerLoads(org.eclipse.dirigible.components.intent.parser.IntentParser.parse(EXPIRING))
                                  .get(0)
                                  .variable();
    }

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:row-wait-generated;DB_CLOSE_DELAY=1000;LOCK_TIMEOUT=10000");
        configuration.setBeans(Map.of("JavaTask", new GeneratedDelegates(), RowFlows.BEAN_NAME, new RowFlows(), EarlyMessages.BEAN_NAME,
                new EarlyMessages()));
        configuration.setAsyncExecutorActivate(true);
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultTimerJobAcquireWaitTime(Duration.ofMillis(100));
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .addString("Reminded.bpmn20.xml", bpmn(REMINDED, "Reminded"))
              .addString("Expiring.bpmn20.xml", bpmn(EXPIRING, "Expiring"))
              .addString("InABranch.bpmn20.xml", bpmn(IN_A_BRANCH, "InABranch"))
              .addString("Twice.bpmn20.xml", bpmn(TWICE, "Twice"))
              .deploy();
    }

    private static String bpmn(String yaml, String process) {
        return UserTaskEndIntentTest.bpmn(yaml, process)
                                    .replace("custom.Count", RowFlowEngineTest.Rounds.class.getName())
                                    .replaceAll("custom\\.(Paused|Remind)",
                                            java.util.regex.Matcher.quoteReplacement(RowFlowEngineTest.Nothing.class.getName()));
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    void theReminderRunsBesideTheWaitingAndEndsNothing() {
        ProcessInstance instance = start("Reminded");
        completeTasks(instance, "call", ROWS);
        awaitRan(instance, "quotesReminded", ROWS);

        Map<String, Long> ran = ran(instance);
        assertEquals(ROWS, ran.get("paused"));
        assertEquals(ROWS - 1, ran.get("remind"), "only the urgent ones: " + ran);
        assertEquals(0, ran.getOrDefault("quotesAnswer", 0L), "everybody is still waited for: " + ran);
        for (int row = 1; row <= ROWS; row++) {
            answer(instance, row);
        }
        awaitEnd(instance);
        assertEquals(1, ran(instance).get("finish"));
    }

    @Test
    void theDeadlineEndsTheWaitingAndTakesItsOwnRoute() {
        ProcessInstance instance = start("Expiring");
        answer(instance, 1);
        awaitEnd(instance);

        Map<String, Long> ran = ran(instance);
        assertEquals(1, ran.get("late"));
        assertEquals(0, ran.getOrDefault("finish", 0L), ran.toString());
    }

    @Test
    void inAParallelBranchTheStepIsOneBranch() {
        ProcessInstance instance = start("InABranch");
        awaitRan(instance, "remind", ROWS);
        answer(instance, 1);
        answer(instance, 3);
        completeTasks(instance, "review", 1);
        awaitEnd(instance);

        assertEquals(1, ran(instance).get("finish"));
    }

    @Test
    void enteredAgainItAsksEverybodyAgain() {
        ProcessInstance instance = start("Twice");
        answer(instance, 1);
        awaitRan(instance, "count", 1);
        answer(instance, 1);
        awaitEnd(instance);

        assertEquals(1, ran(instance).get("finish"));
    }

    private static ProcessInstance start(String process) {
        return engine.getRuntimeService()
                     .startProcessInstanceByKey(process, Map.of("Id", 7, "Rounds", 0));
    }

    /** Answers for a row as soon as the step waits for it. */
    private static void answer(ProcessInstance instance, int row) {
        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> {
                   try {
                       return engine.getRuntimeService()
                                    .createActivityInstanceQuery()
                                    .processInstanceId(instance.getId())
                                    .activityId("quotesAnswer")
                                    .unfinished()
                                    .count() > 0
                               && RowWaitAnswers.deliver(engine, instance.getId(), "quotes", List.of("a", "b", "c")
                                                                                                 .get(row - 1),
                                       List.of(String.valueOf(row)));
                   } catch (FlowableOptimisticLockingException concurrentJob) {
                       return false; // a reminder moved the instance meanwhile - the next poll answers
                   }
               });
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
