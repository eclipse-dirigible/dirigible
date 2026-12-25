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

import java.util.Set;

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
}
