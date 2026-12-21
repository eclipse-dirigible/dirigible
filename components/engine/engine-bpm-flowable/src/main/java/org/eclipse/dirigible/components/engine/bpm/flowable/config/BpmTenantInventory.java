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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.base.tenant.TenantProcessCount;
import org.eclipse.dirigible.components.base.tenant.TenantProcessInventory;
import org.eclipse.dirigible.components.engine.bpm.SystemBpmProcess;
import org.flowable.engine.ManagementService;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.repository.ProcessDefinition;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Counts what runs for a tenant in the process engine: its process instances, the user tasks that
 * wait for a person, the timers and the messages its instances wait on.
 *
 * <p>
 * The engine is shared by the tenants and every query here names the tenant, as
 * {@link BpmTenantSuspension} and {@link BpmTenantTeardown} do. Everything is <b>counted by the
 * engine</b> - no instance, task or job is loaded - so the read costs the same for a tenant with
 * ten instances and for one with a hundred thousand; what grows it is the number of processes the
 * tenant has running instances of.
 *
 * <p>
 * What is counted is what ends with the tenant:
 * <ul>
 * <li>an instance that is active or suspended, a called one included, under its own process;</li>
 * <li>a timer an <b>instance</b> waits on, also while the instance is suspended (the engine keeps
 * it among its suspended jobs then). The timer of a process's timer start event is the definition's
 * and waits for no instance - it is not counted;</li>
 * <li>a message or a signal an <b>instance</b> waits for. The subscription of a message start event
 * is the definition's - it is not counted.</li>
 * </ul>
 * The platform's own processes ({@link SystemBpmProcess}) are not the tenant's work.
 */
@Component
class BpmTenantInventory implements TenantProcessInventory {

    /** The engine's event subscription types that are a wait of an instance. */
    private static final List<String> WAITS = List.of("message", "signal");

    private final ProcessEngine processEngine;

    private final Set<String> systemProcesses;

    BpmTenantInventory(ProcessEngine processEngine, ObjectProvider<SystemBpmProcess> systemProcesses) {
        this.processEngine = processEngine;
        this.systemProcesses = systemProcesses.stream()
                                              .map(SystemBpmProcess::getIdentifier)
                                              .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public List<TenantProcessCount> count(String tenantId) {
        // every version of every process of the tenant, the newest of a process last
        List<ProcessDefinition> definitions = processEngine.getRepositoryService()
                                                           .createProcessDefinitionQuery()
                                                           .processDefinitionTenantId(tenantId)
                                                           .orderByProcessDefinitionKey()
                                                           .asc()
                                                           .orderByProcessDefinitionVersion()
                                                           .asc()
                                                           .list();
        Map<String, List<ProcessDefinition>> versionsByKey = new LinkedHashMap<>();
        for (ProcessDefinition definition : definitions) {
            if (!systemProcesses.contains(definition.getKey())) {
                versionsByKey.computeIfAbsent(definition.getKey(), key -> new ArrayList<>())
                             .add(definition);
            }
        }
        List<TenantProcessCount> counts = new ArrayList<>();
        for (Map.Entry<String, List<ProcessDefinition>> process : versionsByKey.entrySet()) {
            String key = process.getKey();
            long instances = processEngine.getRuntimeService()
                                          .createProcessInstanceQuery()
                                          .processInstanceTenantId(tenantId)
                                          .processDefinitionKey(key)
                                          .count();
            if (instances == 0) {
                // nothing of this process runs, so nothing of it waits either
                continue;
            }
            long openTasks = processEngine.getTaskService()
                                          .createTaskQuery()
                                          .taskTenantId(tenantId)
                                          .processDefinitionKey(key)
                                          .count();
            List<ProcessDefinition> versions = process.getValue();
            String name = versions.getLast()
                                  .getName();
            counts.add(new TenantProcessCount(key, name == null || name.isBlank() ? key : name, instances, openTasks, timers(tenantId, key),
                    waits(tenantId, versions)));
        }
        return counts;
    }

    /**
     * The timers the tenant's instances of a process wait on: all of the process's timer jobs but the
     * definition's own (a timer start event's), waiting or suspended with their instance.
     */
    private long timers(String tenantId, String processKey) {
        ManagementService management = processEngine.getManagementService();
        long waiting = management.createTimerJobQuery()
                                 .jobTenantId(tenantId)
                                 .processDefinitionKey(processKey)
                                 .count()
                - management.createTimerJobQuery()
                            .jobTenantId(tenantId)
                            .processDefinitionKey(processKey)
                            .withoutProcessInstanceId()
                            .count();
        long suspended = management.createSuspendedJobQuery()
                                   .jobTenantId(tenantId)
                                   .processDefinitionKey(processKey)
                                   .timers()
                                   .count()
                - management.createSuspendedJobQuery()
                            .jobTenantId(tenantId)
                            .processDefinitionKey(processKey)
                            .timers()
                            .withoutProcessInstanceId()
                            .count();
        return waiting + suspended;
    }

    /**
     * The messages and signals the tenant's instances of a process wait for: the subscriptions of every
     * version of the process but the definitions' own (a message or signal start event's). A
     * subscription is asked for by definition, which is one version - there is no query of it by key.
     */
    private long waits(String tenantId, List<ProcessDefinition> versions) {
        RuntimeService runtime = processEngine.getRuntimeService();
        long waits = 0;
        for (ProcessDefinition version : versions) {
            for (String type : WAITS) {
                waits += runtime.createEventSubscriptionQuery()
                                .tenantId(tenantId)
                                .processDefinitionId(version.getId())
                                .eventType(type)
                                .count()
                        - runtime.createEventSubscriptionQuery()
                                 .tenantId(tenantId)
                                 .processDefinitionId(version.getId())
                                 .eventType(type)
                                 .withoutProcessInstanceId()
                                 .count();
            }
        }
        return waits;
    }
}
