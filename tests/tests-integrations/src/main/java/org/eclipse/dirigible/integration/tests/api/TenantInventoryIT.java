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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.flowable.engine.ProcessEngine;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The inventory of what runs for a tenant, on one instance with two tenants (#9510): a process
 * whose instance waits on a user task, a timer and a message at once runs in one of them; the
 * provisioning system reads that tenant's counts, the other's are empty, and they are the same
 * while the tenant is suspended. The answer is counts and names - nothing of an instance.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TenantInventoryIT extends IntegrationTest {

    private static final String PROVISIONING = "/services/tenant-provisioning/tenants/";
    private static final String PROJECT = "tenant-inventory-it";
    private static final String PROCESS = "tenant-inventory-it-order";
    private static final String PROCESS_NAME = "Tenant inventory IT order";
    private static final String BUSINESS_KEY = "inventory-it-business-key";
    private static final String VARIABLE = "inventory-it-variable-value";
    private static final Duration WAIT = Duration.ofSeconds(120);

    private static DirigibleTestTenant alpha;
    private static DirigibleTestTenant beta;
    private static final List<String> alphaInstances = new ArrayList<>();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private ProcessEngine processEngine;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeAll
    static void enableTheApi() {
        DirigibleConfig.MULTI_TENANT_MODE_ENABLED.setBooleanValue(true);
        DirigibleConfig.TENANT_PROVISIONING_API_ENABLED.setBooleanValue(true);
    }

    @BeforeEach
    void provisionTheTenantsOnce() {
        if (alpha != null) {
            return;
        }
        DirigibleTestTenant first = new DirigibleTestTenant("inventoryalpha");
        DirigibleTestTenant second = new DirigibleTestTenant("inventorybeta");
        createTenants(first, second);
        waitForTenantsProvisioning(List.of(first, second));
        publishTheProcess();
        alpha = first;
        beta = second;
    }

    @Test
    @Order(1)
    void aTenantWithNothingRunningHasAnEmptyInventory() throws Exception {
        // the platform's own processes are deployed for the tenant and are not its work
        for (DirigibleTestTenant tenant : List.of(alpha, beta)) {
            mvc.perform(get(PROVISIONING + tenant.getId() + "/inventory").with(provisioner()))
               .andExpect(status().isOk())
               .andExpect(jsonPath("$.processInstances").value(0))
               .andExpect(jsonPath("$.openTasks").value(0))
               .andExpect(jsonPath("$.timers").value(0))
               .andExpect(jsonPath("$.waitingMessages").value(0))
               .andExpect(jsonPath("$.byProcess").isEmpty());
        }
    }

    @Test
    @Order(2)
    void whatRunsForATenantIsCountedForItAlone() throws Exception {
        alphaInstances.add(start(alpha));
        alphaInstances.add(start(alpha));

        assertTheInventoryOfAlpha();
        mvc.perform(get(PROVISIONING + beta.getId() + "/inventory").with(provisioner()))
           .andExpect(status().isOk())
           .andExpect(jsonPath("$.processInstances").value(0))
           .andExpect(jsonPath("$.byProcess").isEmpty());
    }

    @Test
    @Order(3)
    void aSuspendedTenantsInventoryIsWhatItWas() throws Exception {
        changeStatus(alpha, "SUSPENDED");
        try {
            assertTheInventoryOfAlpha();
        } finally {
            changeStatus(alpha, "PROVISIONED");
        }
        assertTheInventoryOfAlpha();
    }

    @Test
    @Order(4)
    void theRouteIsTheProvisionersAndAnswersATenantThatExists() throws Exception {
        mvc.perform(get(PROVISIONING + alpha.getId() + "/inventory").with(user("somebody").roles("Owner")))
           .andExpect(status().isForbidden());
        mvc.perform(get(PROVISIONING + "inventory-ghost/inventory").with(provisioner()))
           .andExpect(status().isNotFound())
           .andExpect(jsonPath("$.status").value(404))
           .andExpect(jsonPath("$.message").exists());
    }

    /**
     * Two instances, each waiting on a user task, a timer and a message - and nothing else answered.
     */
    private void assertTheInventoryOfAlpha() throws Exception {
        String body = mvc.perform(get(PROVISIONING + alpha.getId() + "/inventory").with(provisioner()))
                         .andExpect(status().isOk())
                         .andExpect(jsonPath("$.processInstances").value(2))
                         .andExpect(jsonPath("$.openTasks").value(2))
                         .andExpect(jsonPath("$.timers").value(2))
                         .andExpect(jsonPath("$.waitingMessages").value(2))
                         .andExpect(jsonPath("$.byProcess.length()").value(1))
                         .andExpect(jsonPath("$.byProcess[0].process").value(PROCESS))
                         .andExpect(jsonPath("$.byProcess[0].name").value(PROCESS_NAME))
                         .andExpect(jsonPath("$.byProcess[0].instances").value(2))
                         .andExpect(jsonPath("$.byProcess[0].openTasks").value(2))
                         .andExpect(jsonPath("$.byProcess[0].timers").value(2))
                         .andExpect(jsonPath("$.byProcess[0].waitingMessages").value(2))
                         .andReturn()
                         .getResponse()
                         .getContentAsString();

        // counts and names only: the fields are these, and nothing of an instance is among the values
        JsonNode inventory = json.readTree(body);
        assertEquals(Set.of("processInstances", "openTasks", "timers", "waitingMessages", "byProcess"), fields(inventory));
        assertEquals(Set.of("process", "name", "instances", "openTasks", "timers", "waitingMessages"), fields(inventory.get("byProcess")
                                                                                                                       .get(0)));
        for (String instance : alphaInstances) {
            assertFalse(body.contains(instance), body);
        }
        assertFalse(body.contains(BUSINESS_KEY), body);
        assertFalse(body.contains(VARIABLE), body);
    }

    private static Set<String> fields(JsonNode node) {
        return new TreeSet<>(node.propertyNames());
    }

    private static RequestPostProcessor provisioner() {
        return user("provisioner").roles("TENANT_PROVISIONER");
    }

    private void changeStatus(DirigibleTestTenant tenant, String status) throws Exception {
        mvc.perform(put(PROVISIONING + tenant.getId() + "/status").with(provisioner())
                                                                  .contentType(MediaType.APPLICATION_JSON)
                                                                  .content("{\"status\":\"" + status + "\"}"))
           .andExpect(status().isOk());
    }

    /** Starts an instance for the tenant; the process reaches a tenant with its synchronization. */
    private String start(DirigibleTestTenant tenant) {
        String[] started = new String[1];
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .ignoreExceptions()
                  .until(() -> {
                      started[0] = processEngine.getRuntimeService()
                                                .createProcessInstanceBuilder()
                                                .processDefinitionKey(PROCESS)
                                                .tenantId(tenant.getId())
                                                .businessKey(BUSINESS_KEY)
                                                .variable("note", VARIABLE)
                                                .start()
                                                .getId();
                      return true;
                  });
        return started[0];
    }

    private void publishTheProcess() {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/order.bpmn", """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="http://www.flowable.org/processdef">
                  <message id="tenantInventoryItReply" name="tenantInventoryItReply"></message>
                  <process id="%s" name="%s" isExecutable="true">
                    <startEvent id="start"></startEvent>
                    <parallelGateway id="fork"></parallelGateway>
                    <userTask id="approve" name="Approve"></userTask>
                    <intermediateCatchEvent id="pause">
                      <timerEventDefinition><timeDuration>PT10H</timeDuration></timerEventDefinition>
                    </intermediateCatchEvent>
                    <intermediateCatchEvent id="awaitReply">
                      <messageEventDefinition messageRef="tenantInventoryItReply"></messageEventDefinition>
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
                """.formatted(PROCESS, PROCESS_NAME)
                   .getBytes(StandardCharsets.UTF_8),
                false, "application/octet-stream", true);
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
