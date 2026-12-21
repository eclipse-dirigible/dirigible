/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.tenant;

/**
 * What runs for a tenant of one process, as numbers: the answer a {@link TenantProcessInventory}
 * gives for each process the tenant has running instances of.
 *
 * <p>
 * It carries <b>counts and names only</b>. No instance id, no business key, no variable and no
 * assignee belongs here: the system that reads it tells a person how much is under way, and must
 * not learn more than that.
 *
 * @param process the process definition's key
 * @param name the process definition's name, its newest version's; the key when it has none
 * @param instances the tenant's running instances of the process, active or suspended
 * @param openTasks the user tasks of those instances that wait for a person
 * @param timers the timers those instances wait on
 * @param waitingMessages the messages and signals those instances wait for
 */
public record TenantProcessCount(String process, String name, long instances, long openTasks, long timers, long waitingMessages) {
}
