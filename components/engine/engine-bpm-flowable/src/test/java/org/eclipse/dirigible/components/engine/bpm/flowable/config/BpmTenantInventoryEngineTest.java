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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.stream.Stream;

import org.eclipse.dirigible.components.base.tenant.TenantProcessCount;
import org.eclipse.dirigible.components.engine.bpm.SystemBpmProcess;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * What runs for a tenant, counted on a REAL Flowable engine (in-memory, nothing executes jobs): an
 * instance of {@code inventory-order} waits on a user task, a timer and a message at once, so each
 * count of it is its number of instances - whatever was counted that is not an instance's shows as
 * a difference (#9510).
 */
class BpmTenantInventoryEngineTest {

    private static final String ALPHA = "inventory-alpha";
    private static final String BETA = "inventory-beta";
    private static final String ORDER = "inventory-order";
    private static final String REMINDER = "inventory-reminder";
    private static final String SYSTEM = "inventory-system";

    /** Waits on a user task, a timer and a message at once. */
    private static final String ORDER_XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="http://www.flowable.org/processdef">
              <message id="inventoryReply" name="inventoryReply"></message>
              <process id="%s" name="%s" isExecutable="true">
                <startEvent id="start"></startEvent>
                <parallelGateway id="fork"></parallelGateway>
                <userTask id="approve" name="Approve"></userTask>
                <intermediateCatchEvent id="pause">
                  <timerEventDefinition><timeDuration>PT10H</timeDuration></timerEventDefinition>
                </intermediateCatchEvent>
                <intermediateCatchEvent id="awaitReply">
                  <messageEventDefinition messageRef="inventoryReply"></messageEventDefinition>
                </intermediateCatchEvent>
                <parallelGateway id="join"></parallelGateway>
                <endEvent id="end"></endEvent>
                <sequenceFlow id="f1" sourceRef="start" targetRef="fork"></sequenceFlow>
                <sequenceFlow id="f2" sourceRef="fork" targetRef="approve"></sequenceFlow>
                <sequenceFlow id="f3" sourceRef="fork" targetRef="pause"></sequenceFlow>
                <sequenceFlow id="f4" sourceRef="fork" targetRef="awaitReply"></sequenceFlow>
                <sequenceFlow id="f5" sourceRef="approve" targetRef="join"></sequenceFlow>
                <sequenceFlow id="f6" sourceRef="pause" targetRef="join"></sequenceFlow>
                <sequenceFlow id="f7" sourceRef="awaitReply" targetRef="join"></sequenceFlow>
                <sequenceFlow id="f8" sourceRef="join" targetRef="end"></sequenceFlow>
              </process>
            </definitions>
            """;

    /**
     * Started by hand, by a timer or by a message: the timer and the message subscription of its start
     * events are the definition's, they exist with no instance at all.
     */
    private static final String REMINDER_XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="http://www.flowable.org/processdef">
              <message id="inventoryRemind" name="inventoryRemind"></message>
              <process id="%s" isExecutable="true">
                <startEvent id="byHand"></startEvent>
                <startEvent id="byTimer">
                  <timerEventDefinition><timeDuration>PT10H</timeDuration></timerEventDefinition>
                </startEvent>
                <startEvent id="byMessage">
                  <messageEventDefinition messageRef="inventoryRemind"></messageEventDefinition>
                </startEvent>
                <userTask id="remind" name="Remind"></userTask>
                <endEvent id="end"></endEvent>
                <sequenceFlow id="f1" sourceRef="byHand" targetRef="remind"></sequenceFlow>
                <sequenceFlow id="f2" sourceRef="byTimer" targetRef="remind"></sequenceFlow>
                <sequenceFlow id="f3" sourceRef="byMessage" targetRef="remind"></sequenceFlow>
                <sequenceFlow id="f4" sourceRef="remind" targetRef="end"></sequenceFlow>
              </process>
            </definitions>
            """.formatted(REMINDER);

    private static final String SYSTEM_XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="http://www.flowable.org/processdef">
              <process id="%s" name="A system process" isExecutable="true">
                <startEvent id="start"></startEvent>
                <userTask id="wait" name="Wait"></userTask>
                <endEvent id="end"></endEvent>
                <sequenceFlow id="f1" sourceRef="start" targetRef="wait"></sequenceFlow>
                <sequenceFlow id="f2" sourceRef="wait" targetRef="end"></sequenceFlow>
              </process>
            </definitions>
            """.formatted(SYSTEM);

    private ProcessEngine engine;
    private BpmTenantInventory inventory;

    @BeforeEach
    void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:tenant-inventory-test-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        engine = configuration.buildProcessEngine();
        for (String tenant : List.of(ALPHA, BETA)) {
            deploy(tenant, "order.bpmn20.xml", ORDER_XML.formatted(ORDER, "Order approval"));
            deploy(tenant, "reminder.bpmn20.xml", REMINDER_XML);
            deploy(tenant, "system.bpmn20.xml", SYSTEM_XML);
        }
        SystemBpmProcess system = mock(SystemBpmProcess.class);
        when(system.getIdentifier()).thenReturn(SYSTEM);
        @SuppressWarnings("unchecked")
        ObjectProvider<SystemBpmProcess> systemProcesses = mock(ObjectProvider.class);
        when(systemProcesses.stream()).thenAnswer(invocation -> Stream.of(system));
        inventory = new BpmTenantInventory(engine, systemProcesses);
    }

    @AfterEach
    void stopEngine() {
        engine.close();
    }

    @Test
    void aTenantWithNothingRunningHasNoEntry() {
        // the definitions are deployed, with the timer and the subscription of the reminder's start events
        assertEquals(List.of(), inventory.count(ALPHA));
        assertEquals(List.of(), inventory.count("inventory-nobody"));
    }

    @Test
    void theInstancesAndWhatTheyWaitOnAreCountedByProcessForTheTenantAlone() {
        start(ALPHA, ORDER);
        start(ALPHA, ORDER);
        start(ALPHA, REMINDER);
        start(BETA, ORDER);

        assertEquals(List.of(new TenantProcessCount(ORDER, "Order approval", 2, 2, 2, 2),
                // a process without a name is called by its key; its start events' timer and message are not an
                // instance's
                new TenantProcessCount(REMINDER, REMINDER, 1, 1, 0, 0)), inventory.count(ALPHA));
        assertEquals(List.of(new TenantProcessCount(ORDER, "Order approval", 1, 1, 1, 1)), inventory.count(BETA));
    }

    @Test
    void theSystemProcessesAreNotTheTenantsWork() {
        start(ALPHA, SYSTEM);
        start(ALPHA, ORDER);

        assertEquals(List.of(new TenantProcessCount(ORDER, "Order approval", 1, 1, 1, 1)), inventory.count(ALPHA));
    }

    /**
     * A suspended instance's timer is kept among the engine's suspended jobs: it is still its timer.
     */
    @Test
    void aSuspendedTenantsInventoryIsWhatItWas() {
        start(ALPHA, ORDER);
        start(ALPHA, REMINDER);
        start(BETA, ORDER);
        List<TenantProcessCount> before = inventory.count(ALPHA);
        BpmTenantSuspension suspension = new BpmTenantSuspension(engine, BpmTenantSuspensionTest.suspendedTenants(), List.of());

        suspension.suspend(ALPHA);
        assertEquals(0, engine.getManagementService()
                              .createTimerJobQuery()
                              .jobTenantId(ALPHA)
                              .processDefinitionKey(ORDER)
                              .count(),
                "the instance's timer is no waiting timer job while it is suspended");
        assertEquals(before, inventory.count(ALPHA));
        assertEquals(List.of(new TenantProcessCount(ORDER, "Order approval", 1, 1, 1, 1)), inventory.count(BETA));

        suspension.resume(ALPHA);
        assertEquals(before, inventory.count(ALPHA));
    }

    /** Instances stay on the version they were started on; the process is one, named as its newest. */
    @Test
    void theVersionsOfAProcessAreOneProcessNamedAsItsNewest() {
        start(ALPHA, ORDER);
        deploy(ALPHA, "order.bpmn20.xml", ORDER_XML.formatted(ORDER, "Order approval, revised"));
        start(ALPHA, ORDER);
        start(ALPHA, ORDER);

        assertEquals(List.of(new TenantProcessCount(ORDER, "Order approval, revised", 3, 3, 3, 3)), inventory.count(ALPHA));
    }

    private void deploy(String tenant, String resource, String xml) {
        engine.getRepositoryService()
              .createDeployment()
              .tenantId(tenant)
              .addString(resource, xml)
              .deploy();
    }

    private void start(String tenant, String process) {
        engine.getRuntimeService()
              .startProcessInstanceByKeyAndTenantId(process, tenant);
    }
}
