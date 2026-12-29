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

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;

/**
 * Names the process instances of a tenant that go on while the tenant is suspended.
 *
 * <p>
 * A suspended tenant runs nothing: {@link BpmTenantSuspension} suspends every active process
 * instance of it. The exception is work the platform itself does <b>on</b> the tenant for the
 * system that suspended it - a copy of its data is taken of a tenant nobody can change. A module
 * that runs such a process registers a bean of this type; the suspension leaves the instances it
 * names running.
 *
 * <p>
 * It is not for an application's processes: an implementation names instances of the platform's own
 * system processes only, and only those the provisioning system asked for.
 */
public interface RunsWhileTenantSuspended {

    /**
     * The process instances of the tenant that are not suspended with it.
     *
     * @param tenantId the tenant that is being suspended
     * @return the ids of the instances that go on, called instances included; never {@code null}
     */
    Set<String> processInstanceIds(String tenantId);

    /**
     * The instance a module started, with the instances it called. Until the module has saved the
     * instance's id, the instances it started with a business key it knew beforehand: a suspension may
     * ask between the start and the save (#9877).
     *
     * @param processEngine the process engine
     * @param tenantId the tenant
     * @param processInstanceId the instance's id as the module saved it, or {@code null} while it has
     *        not
     * @param processKey the key of the process definition
     * @param businessKey the business key the process was started with
     * @return the ids of the instances and of those they called; empty when none has started
     */
    static Set<String> started(ProcessEngine processEngine, String tenantId, String processInstanceId, String processKey,
            String businessKey) {
        RuntimeService runtime = processEngine.getRuntimeService();
        List<String> startedIds = processInstanceId != null ? List.of(processInstanceId)
                : runtime.createProcessInstanceQuery()
                         .processInstanceTenantId(tenantId)
                         .processDefinitionKey(processKey)
                         .processInstanceBusinessKey(businessKey)
                         .list()
                         .stream()
                         .map(ProcessInstance::getId)
                         .toList();
        Set<String> instanceIds = new HashSet<>(startedIds);
        for (String startedId : startedIds) {
            for (ProcessInstance called : runtime.createProcessInstanceQuery()
                                                 .superProcessInstanceId(startedId)
                                                 .list()) {
                instanceIds.add(called.getId());
            }
        }
        return instanceIds;
    }
}
