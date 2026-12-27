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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A parallel join waits for one token per branch (#9882), generated from the intent and run on a
 * REAL Flowable engine: a decision inside a branch that rejoins from both arms, the nested example
 * of the assistant guide, and a non-cancelling {@code timeout} inside a branch all run to the end.
 */
class ParallelJoinEngineTest {

    /** The example of #9882: a decision in a branch rejoins from both arms with {@code else: join}. */
    private static final String DECISION_IN_A_BRANCH = """
            name: probe
            entities:
              - name: Review
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: amount,  type: integer }
                  - { name: outcome, type: string, length: 40 }
                  - { name: left,    type: string, length: 40 }
                  - { name: right,   type: string, length: 40 }
            processes:
              - name: ReviewFlow
                trigger: { onCreate: Review }
                steps:
                  - { name: reviews,     kind: parallel,    args: { branches: [checkAmount, legal], next: finish } }
                  - { name: checkAmount, kind: decision,    args: { if: "amount > 1000", then: escalate, else: join } }
                  - { name: escalate,    kind: serviceTask, args: { setField: left,    value: "escalated" } }
                  - { name: legal,       kind: serviceTask, args: { setField: right,   value: "legal" } }
                  - { name: finish,      kind: serviceTask, args: { setField: outcome, value: "done" } }
                  - { name: done,        kind: end }
            """;

    /** The nested example of the parallel section of {@code intent-assistant-guide.md}, verbatim. */
    private static final String GUIDE_NESTED = """
            name: guide
            entities:
              - name: OrderStatus
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: SalesOrder
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                  - { name: note, type: string, length: 200 }
                relations:
                  - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
                  - { name: TechStatus, kind: manyToOne, to: OrderStatus }
            processes:
              - name: OrderReview
                trigger: { onCreate: SalesOrder }
                steps:
                  - { name: reviews, kind: parallel, args: { branches: [techReview, commercial], next: consolidate } }
                  - { name: techReview,  kind: userTask,    args: { assignee: engineer, form: ReviewOrder, next: techSignoff } }
                  - { name: techSignoff, kind: serviceTask, args: { setRelationField: TechStatus, value: 2 } }
                  - { name: commercial,  kind: parallel,    args: { branches: [pricing, legal] } }
                  - { name: pricing,     kind: decision,    args: { if: "amount > 1000", then: escalate, else: join } }
                  - { name: escalate,    kind: userTask,    args: { assignee: manager, form: ReviewOrder } }
                  - { name: legal,       kind: userTask,    args: { assignee: legal,   form: ReviewOrder } }
                  - { name: consolidate, kind: serviceTask, args: { setRelationField: Status, value: 3 } }
            forms:
              - { name: ReviewOrder, forEntity: SalesOrder, fields: [note, Status], editable: [note], actions: [approve] }
            """;

    /** A reminder that does not cancel its task: its chain is a second token in the branch. */
    private static final String TIMEOUT_IN_A_BRANCH = """
            name: reminders
            entities:
              - name: Claim
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: note,   type: string, length: 40 }
                  - { name: result, type: string, length: 40 }
            processes:
              - name: ClaimFlow
                trigger: { onCreate: Claim }
                steps:
                  - { name: checks, kind: parallel, args: { branches: [review, audit], next: close } }
                  - { name: review, kind: userTask, args: { assignee: approver, timeout: { after: PT1H, then: remind } } }
                  - { name: remind, kind: serviceTask, args: { setField: note, value: "reminded" } }
                  - { name: audit,  kind: serviceTask, args: { setField: result, value: "audited" } }
                  - { name: close,  kind: serviceTask, args: { setField: result, value: "closed" } }
            """;

    private static ProcessEngine engine;

    /**
     * Stands in for the platform's {@code JavaTask} dispatcher, which runs every generated handler: a
     * step's work is irrelevant here, only which way the token goes.
     */
    public static class NoOpJavaTask implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            // the route is what is under test
        }
    }

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:parallel-join-test;DB_CLOSE_DELAY=1000");
        configuration.setBeans(Map.of("JavaTask", new NoOpJavaTask()));
        configuration.setAsyncExecutorActivate(true);
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .addString("ReviewFlow.bpmn20.xml", UserTaskEndIntentTest.bpmn(DECISION_IN_A_BRANCH, "ReviewFlow"))
              .addString("OrderReview.bpmn20.xml", UserTaskEndIntentTest.bpmn(GUIDE_NESTED, "OrderReview"))
              .addString("ClaimFlow.bpmn20.xml", UserTaskEndIntentTest.bpmn(TIMEOUT_IN_A_BRANCH, "ClaimFlow"))
              .deploy();
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    void theDecisionsDefaultArmReachesTheJoinAndTheForksNextRuns() {
        ProcessInstance instance = start("ReviewFlow", 10);

        Set<String> ran = driveToEnd(instance);

        assertTrue(ran.contains("finish"), "the fork's next runs once both branches are done, ran " + ran);
        assertFalse(ran.contains("escalate"), "a small amount is not escalated, ran " + ran);
    }

    @Test
    void theDecisionsConditionedArmReachesTheJoinAndTheForksNextRuns() {
        ProcessInstance instance = start("ReviewFlow", 5000);

        Set<String> ran = driveToEnd(instance);

        assertTrue(ran.containsAll(List.of("escalate", "legal", "finish")), "every branch and the fork's next ran, ran " + ran);
    }

    @Test
    void theGuidesNestedExampleRunsToTheEndWithoutTheEscalation() {
        Set<String> ran = driveToEnd(start("OrderReview", 10));

        assertTrue(ran.containsAll(List.of("techSignoff", "legal", "consolidate")), "ran " + ran);
        assertFalse(ran.contains("escalate"), "ran " + ran);
    }

    @Test
    void theGuidesNestedExampleRunsToTheEndThroughTheEscalation() {
        Set<String> ran = driveToEnd(start("OrderReview", 5000));

        assertTrue(ran.containsAll(List.of("techSignoff", "escalate", "legal", "consolidate")), "ran " + ran);
    }

    @Test
    void aTimeoutThatNeverFiresDoesNotHoldTheJoin() {
        Set<String> ran = driveToEnd(start("ClaimFlow", 0));

        assertTrue(ran.containsAll(List.of("review", "audit", "close")), "ran " + ran);
        assertFalse(ran.contains("remind"), "ran " + ran);
    }

    @Test
    void aReminderChainDoesNotCountAsTheBranchArrivingAtTheJoin() {
        ProcessInstance instance = start("ClaimFlow", 0);
        Job timer = await().atMost(Duration.ofSeconds(30))
                           .until(() -> engine.getManagementService()
                                              .createTimerJobQuery()
                                              .processInstanceId(instance.getId())
                                              .singleResult(),
                                   job -> job != null);
        engine.getManagementService()
              .moveTimerToExecutableJob(timer.getId());
        await().atMost(Duration.ofSeconds(30))
               .until(() -> ran(instance).containsAll(List.of("remind", "audit")) && engine.getManagementService()
                                                                                           .createJobQuery()
                                                                                           .processInstanceId(instance.getId())
                                                                                           .count() == 0);

        assertEquals(1, engine.getTaskService()
                              .createTaskQuery()
                              .processInstanceId(instance.getId())
                              .taskDefinitionKey("review")
                              .count(),
                "the review still waits for its person, ran " + ran(instance));
        assertFalse(ran(instance).contains("close"),
                "the reminder and the other branch must not pass the join while the review still waits");

        Set<String> ran = driveToEnd(instance);
        assertTrue(ran.contains("close"), "the review's own completion lets the join pass, ran " + ran);
    }

    @Test
    void everyJoinHasOneIncomingFlowPerBranch() {
        String bpmn = UserTaskEndIntentTest.bpmn(DECISION_IN_A_BRANCH, "ReviewFlow");

        assertEquals(2, bpmn.split("targetRef=\"reviewsJoin\"", -1).length - 1, "two branches, two flows into the join, in:\n" + bpmn);
    }

    /**
     * Every way out at once (the shape of the independent review): an {@code endOn} and a reminder to
     * {@code join}, an {@code onError} into a decision inside a decision, and a nested fork with no
     * {@code next} holding a reminder chain and a decision branch.
     */
    @Test
    void everyJoinIsReachedOncePerBranchWhateverTheWaysOut() {
        String bpmn = UserTaskEndIntentTest.bpmn("""
                name: purchasing
                entities:
                  - name: RequestStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: PurchaseRequest
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: integer }
                    relations:
                      - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }
                seeds:
                  - name: requestStatuses
                    entity: RequestStatus
                    rows:
                      - { id: 1, name: SUBMITTED }
                      - { id: 2, name: WITHDRAWN }
                processes:
                  - name: Approval
                    trigger: { onCreate: PurchaseRequest }
                    steps:
                      - { name: fork, kind: parallel, args: { branches: [review, provision, inner], next: finish } }
                      - name: review
                        kind: userTask
                        args:
                          assignee: approver
                          timeout: { after: PT1H, then: join }
                          endOn:
                            - { onUpdate: PurchaseRequest, when: "Status == WITHDRAWN", next: join }
                      - { name: provision, kind: serviceTask, args: { delegate: com.example.P, onError: d1, next: join } }
                      - { name: d1, kind: decision, args: { if: "amount > 10", then: d2, else: join } }
                      - { name: d2, kind: decision, args: { if: "amount > 100", then: join, else: join } }
                      - { name: inner, kind: parallel, args: { branches: [ia, ib] } }
                      - { name: ia, kind: userTask, args: { assignee: approver, timeout: { after: PT1H, then: nag } } }
                      - { name: nag, kind: serviceTask, args: { delegate: com.example.N } }
                      - { name: ib, kind: decision, args: { if: "amount > 5", then: ib2, else: join } }
                      - { name: ib2, kind: serviceTask, args: { delegate: com.example.B } }
                      - { name: finish, kind: serviceTask, args: { delegate: com.example.F } }
                """, "Approval");

        assertEquals(3, incoming(bpmn, "forkJoin"), "three branches, three flows into the outer join, in:\n" + bpmn);
        assertEquals(2, incoming(bpmn, "innerJoin"), "two branches, two flows into the nested join, in:\n" + bpmn);
        assertTrue(
                bpmn.contains("id=\"flow_reviewTimeout_end\" sourceRef=\"reviewTimeout\" targetRef=\"end\"")
                        && bpmn.contains("id=\"flow_nag_end\" sourceRef=\"nag\" targetRef=\"end\""),
                "a reminder chain ends beside its branch, in:\n" + bpmn);
        for (String merge : List.of("forkJoin_review", "forkJoin_provision", "innerJoin_ib")) {
            assertTrue(bpmn.contains("BPMNShape_" + merge + "\""), "the merge [" + merge + "] is laid out, in:\n" + bpmn);
        }
    }

    private static int incoming(String bpmn, String node) {
        return bpmn.split("targetRef=\"" + node + "\"", -1).length - 1;
    }

    @Test
    void anExpireRouteMeetsItsTasksOwnWayBeforeTheJoin() {
        String bpmn = UserTaskEndIntentTest.bpmn(
                TIMEOUT_IN_A_BRANCH.replace("{ name: note,   type: string, length: 40 }",
                        "{ name: note,   type: string, length: 40 }\n      - { name: validUntil, type: date }")
                                   .replace("timeout: { after: PT1H, then: remind }", "expire: { until: validUntil, then: remind }"),
                "ClaimFlow");

        assertEquals(2, bpmn.split("targetRef=\"checksJoin\"", -1).length - 1, "two branches, two flows into the join, in:\n" + bpmn);
        assertTrue(bpmn.contains("sourceRef=\"remind\" targetRef=\"checksJoin_review\""),
                "the withdrawn task's route is the branch's other way out, in:\n" + bpmn);
    }

    private static ProcessInstance start(String process, int amount) {
        return engine.getRuntimeService()
                     .startProcessInstanceByKey(process, Map.of("Amount", amount));
    }

    /** Completes every user task as it comes until the instance ends, and answers what ran. */
    private static Set<String> driveToEnd(ProcessInstance instance) {
        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> {
                   for (Task task : engine.getTaskService()
                                          .createTaskQuery()
                                          .processInstanceId(instance.getId())
                                          .list()) {
                       try {
                           engine.getTaskService()
                                 .complete(task.getId());
                       } catch (FlowableOptimisticLockingException concurrentJob) {
                           // a branch's async job moved the instance meanwhile - the next poll completes it
                       }
                   }
                   return engine.getHistoryService()
                                .createHistoricProcessInstanceQuery()
                                .processInstanceId(instance.getId())
                                .finished()
                                .count() == 1;
               });
        return ran(instance);
    }

    /** The activities the instance has completed. */
    private static Set<String> ran(ProcessInstance instance) {
        return engine.getHistoryService()
                     .createHistoricActivityInstanceQuery()
                     .processInstanceId(instance.getId())
                     .finished()
                     .list()
                     .stream()
                     .map(activity -> activity.getActivityId())
                     .collect(Collectors.toSet());
    }
}
