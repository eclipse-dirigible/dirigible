/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.security;

/**
 * Told about the members of a tenant - the strong-interface style, like
 * {@link org.eclipse.dirigible.sdk.job.JobHandler}. A class implementing it (a
 * {@link org.eclipse.dirigible.sdk.component.Component @Component} bean, or a plain class with a
 * no-arg constructor) is handed every {@link TenantMember} signal of the tenant it runs in.
 *
 * <p>
 * The signals exist only where the platform keeps the tenant's users (the tenant provisioning API
 * and its users replica are configured); elsewhere a handler is never called. A sign-in and a
 * snapshot reach the handler after the fact, off the request, in the member's tenant, with no
 * signed-in user: a failure is logged without the member's data and changes nothing else - it never
 * breaks the sign-in or the snapshot. An erasure ({@link TenantMember.Signal#FORGET}) is the
 * exception: it runs inside the erasure, and a failure fails it, so the provisioning system repeats
 * it. Every signal may arrive more than once, and two may arrive at once for the same member - a
 * handler is idempotent.
 *
 * <p>
 * Example:
 *
 * <pre>
 * {@literal @}Component
 * public class EmployeeMembers implements TenantMemberHandler {
 *     public void onMember(TenantMember member) { ... }
 * }
 * </pre>
 */
public interface TenantMemberHandler {

    /**
     * Handles one signal about one member.
     *
     * @param member the member and what happened
     */
    void onMember(TenantMember member);
}
