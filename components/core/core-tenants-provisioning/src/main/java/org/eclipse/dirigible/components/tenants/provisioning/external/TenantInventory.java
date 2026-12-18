/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.provisioning.external;

import java.util.List;

import org.eclipse.dirigible.components.base.tenant.TenantProcessCount;

/**
 * What runs for a tenant at the moment it is asked: the answer of {@code GET
 * tenants/{tenantId}/inventory}. Counts and names only - see {@link TenantProcessCount}.
 *
 * @param processInstances the tenant's running process instances, active or suspended
 * @param openTasks the user tasks that wait for a person
 * @param timers the timers its instances wait on
 * @param waitingMessages the messages and signals its instances wait for
 * @param byProcess the same for every process the tenant has a running instance of
 */
record TenantInventory(long processInstances, long openTasks, long timers, long waitingMessages, List<TenantProcessCount> byProcess) {

    /**
     * Sums the processes' counts.
     *
     * @param byProcess the counts by process
     * @return the inventory
     */
    static TenantInventory of(List<TenantProcessCount> byProcess) {
        long instances = 0;
        long openTasks = 0;
        long timers = 0;
        long waitingMessages = 0;
        for (TenantProcessCount process : byProcess) {
            instances += process.instances();
            openTasks += process.openTasks();
            timers += process.timers();
            waitingMessages += process.waitingMessages();
        }
        return new TenantInventory(instances, openTasks, timers, waitingMessages, List.copyOf(byProcess));
    }
}
