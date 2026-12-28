/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.api.bpm.BpmFacade;
import org.eclipse.dirigible.components.base.tenant.DefaultTenant;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.flowable.engine.ProcessEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.http.ContentType;

/**
 * Hand-written processes, published with their client Java delegates and started over HTTP, end as
 * BPMN describes them where the engine alone does not let them.
 */
// One Dirigible boot for the whole class: every method publishes its own process and removes it.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BpmnRuntimeSemanticsIT extends IntegrationTest {

    private static final String PROJECT = "bpmn-runtime-semantics-it";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private ProcessEngine processEngine;

    @Autowired
    private TenantContext tenantContext;

    @Autowired
    @DefaultTenant
    private Tenant defaultTenant;

    /**
     * An error event subprocess that raises the error it handles: the scope around it catches it
     * (#9901).
     */
    @Test
    void an_error_raised_by_its_own_handler_goes_to_the_scope_around() {
        publish("ErrorAgain", ERROR_AGAIN, "steps/RaiseBad.java", RAISE_BAD);

        String instanceId = startProcess("ErrorAgain");

        assertThat(activities(instanceId)).containsExactly("decide");
        assertThat(processEngine.getHistoryService()
                                .createHistoricActivityInstanceQuery()
                                .processInstanceId(instanceId)
                                .activityId("repair")
                                .count()).describedAs("the handler ran once")
                                         .isEqualTo(1);
    }

    /**
     * A repeating timer whose every round fails once and then succeeds completes all its rounds
     * (#9902).
     */
    @Test
    void every_round_of_a_repeating_timer_has_all_its_attempts() {
        publish("Repeating", REPEATING, "steps/FailOdd.java", FAIL_ODD);

        String instanceId = startProcess("Repeating");

        // Each round waits the engine's ten seconds before its second attempt.
        await().atMost(Duration.ofMinutes(4))
               .pollInterval(Duration.ofSeconds(1))
               .until(() -> processEngine.getManagementService()
                                         .createDeadLetterJobQuery()
                                         .processInstanceId(instanceId)
                                         .count() > 0
                       || rounds(instanceId) == 4);
        assertThat(rounds(instanceId)).isEqualTo(4);
        assertThat(processEngine.getManagementService()
                                .createDeadLetterJobQuery()
                                .processInstanceId(instanceId)
                                .count()).isZero();
        assertThat(processEngine.getManagementService()
                                .createTimerJobQuery()
                                .processInstanceId(instanceId)
                                .count()).describedAs("no fifth round")
                                         .isZero();
        assertThat(activities(instanceId)).containsExactly("work");
    }

    private long rounds(String instanceId) {
        return processEngine.getHistoryService()
                            .createHistoricActivityInstanceQuery()
                            .processInstanceId(instanceId)
                            .activityId("reminded")
                            .finished()
                            .count();
    }

    /** A receive task takes the message it names, as a catch event does (#9904). */
    @Test
    void a_receive_task_and_a_catch_event_take_the_message_alike() {
        for (String wait : List.of("<receiveTask id=\"wait\" messageRef=\"answer\"/>",
                "<intermediateCatchEvent id=\"wait\"><messageEventDefinition messageRef=\"answer\"/></intermediateCatchEvent>")) {
            publish("Receive", RECEIVE.formatted(wait));
            String instanceId = startProcess("Receive");
            assertThat(activities(instanceId)).containsExactly("wait");

            assertThatThrownBy(() -> correlate(instanceId, "question")).isInstanceOf(IllegalArgumentException.class)
                                                                       .hasMessageContaining("is not waiting on a message event");
            correlate(instanceId, "answer");

            assertThat(processEngine.getHistoryService()
                                    .createHistoricProcessInstanceQuery()
                                    .processInstanceId(instanceId)
                                    .finished()
                                    .count()).describedAs(wait)
                                             .isEqualTo(1);
            assertThat(processEngine.getHistoryService()
                                    .createHistoricVariableInstanceQuery()
                                    .processInstanceId(instanceId)
                                    .variableName("reply")
                                    .singleResult()
                                    .getValue()).isEqualTo("yes");
            cleanup();
        }
    }

    /** What the SDK's {@code Process.correlateMessageEvent} calls. */
    private void correlate(String instanceId, String messageName) {
        tenantContext.execute(defaultTenant, () -> {
            BpmFacade.correlateMessageEvent(instanceId, messageName, Map.of("reply", "yes"));
            return null;
        });
    }

    @AfterEach
    void cleanup() {
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
            synchronizationProcessor.forceProcessSynchronizers();
        }
    }

    private void publish(String processKey, String bpmn, String... delegate) {
        if (delegate.length > 0) {
            write(delegate[0], delegate[1], "text/x-java");
        }
        write(processKey + ".bpmn", bpmn, "application/xml");
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void write(String path, String content, String contentType) {
        repository.createResource(PROJECT_PATH + "/" + path, content.getBytes(StandardCharsets.UTF_8), false, contentType, true);
    }

    private String startProcess(String processKey) {
        String body = "{\"processDefinitionKey\":\"" + processKey + "\",\"businessKey\":\"" + PROJECT + "\",\"parameters\":\"{}\"}";
        return restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                  .body(body)
                                                                  .when()
                                                                  .post("/services/bpm/bpm-processes/instance")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .asString());
    }

    private List<String> activities(String instanceId) {
        return processEngine.getRuntimeService()
                            .getActiveActivityIds(instanceId);
    }

    private static final String RAISE_BAD = """
            package steps;

            public class RaiseBad implements org.flowable.engine.delegate.JavaDelegate {
                @Override
                public void execute(org.flowable.engine.delegate.DelegateExecution execution) {
                    throw new org.flowable.engine.delegate.BpmnError("bad");
                }
            }
            """;

    private static final String ERROR_AGAIN = """
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                targetNamespace="http://www.flowable.org/processdef">
              <error id="bad" errorCode="bad"/>
              <process id="ErrorAgain" name="ErrorAgain" isExecutable="true">
                <startEvent id="start"/>
                <subProcess id="part">
                  <startEvent id="partStart"/>
                  <serviceTask id="work" flowable:class="steps.RaiseBad"/>
                  <endEvent id="partEnd"/>
                  <sequenceFlow id="partStart_work" sourceRef="partStart" targetRef="work"/>
                  <sequenceFlow id="work_partEnd" sourceRef="work" targetRef="partEnd"/>
                  <subProcess id="handler" triggeredByEvent="true">
                    <startEvent id="caught"><errorEventDefinition errorRef="bad"/></startEvent>
                    <serviceTask id="repair" flowable:class="steps.RaiseBad"/>
                    <endEvent id="repaired"/>
                    <sequenceFlow id="caught_repair" sourceRef="caught" targetRef="repair"/>
                    <sequenceFlow id="repair_repaired" sourceRef="repair" targetRef="repaired"/>
                  </subProcess>
                </subProcess>
                <boundaryEvent id="outer" attachedToRef="part"><errorEventDefinition errorRef="bad"/></boundaryEvent>
                <userTask id="decide" name="decide" flowable:candidateGroups="ADMINISTRATOR"/>
                <endEvent id="end"/>
                <sequenceFlow id="start_part" sourceRef="start" targetRef="part"/>
                <sequenceFlow id="part_end" sourceRef="part" targetRef="end"/>
                <sequenceFlow id="outer_decide" sourceRef="outer" targetRef="decide"/>
                <sequenceFlow id="decide_end" sourceRef="decide" targetRef="end"/>
              </process>
            </definitions>
            """;

    private static final String FAIL_ODD = """
            package steps;

            import java.util.Map;
            import java.util.concurrent.ConcurrentHashMap;
            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            public class FailOdd implements JavaDelegate {
                private static final Map<String, Integer> CALLS = new ConcurrentHashMap<>();

                @Override
                public void execute(DelegateExecution execution) {
                    if (CALLS.merge(execution.getProcessInstanceId(), 1, Integer::sum) % 2 == 1) {
                        throw new IllegalStateException("not now");
                    }
                }
            }
            """;

    private static final String REPEATING = """
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                targetNamespace="http://www.flowable.org/processdef">
              <process id="Repeating" name="Repeating" isExecutable="true">
                <startEvent id="start"/>
                <userTask id="work" name="work" flowable:candidateGroups="ADMINISTRATOR"/>
                <boundaryEvent id="every" attachedToRef="work" cancelActivity="false">
                  <timerEventDefinition><timeCycle>R4/PT5S</timeCycle></timerEventDefinition>
                </boundaryEvent>
                <serviceTask id="remind" flowable:class="steps.FailOdd"/>
                <endEvent id="end"/>
                <endEvent id="reminded"/>
                <sequenceFlow id="start_work" sourceRef="start" targetRef="work"/>
                <sequenceFlow id="work_end" sourceRef="work" targetRef="end"/>
                <sequenceFlow id="every_remind" sourceRef="every" targetRef="remind"/>
                <sequenceFlow id="remind_reminded" sourceRef="remind" targetRef="reminded"/>
              </process>
            </definitions>
            """;

    private static final String RECEIVE = """
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                targetNamespace="http://www.flowable.org/processdef">
              <message id="answer" name="answer"/>
              <process id="Receive" name="Receive" isExecutable="true">
                <startEvent id="start"/>
                %s
                <endEvent id="end"/>
                <sequenceFlow id="start_wait" sourceRef="start" targetRef="wait"/>
                <sequenceFlow id="wait_end" sourceRef="wait" targetRef="end"/>
              </process>
            </definitions>
            """;
}
