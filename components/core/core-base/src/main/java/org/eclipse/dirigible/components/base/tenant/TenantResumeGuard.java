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

import java.util.Optional;

/**
 * Says whether a suspended tenant may be resumed.
 * <p>
 * A {@link TenantSuspensionParticipant} stops and starts a part of a tenant's runtime and cannot
 * say no. A guard can: it is asked before anything of a suspended tenant is started again, and one
 * reason leaves the tenant suspended, with nothing started. It is for a state in which the tenant's
 * data must not be used - a data import that is running, or one that failed half way.
 */
public interface TenantResumeGuard {

    /**
     * Why the tenant must stay suspended.
     *
     * @param tenantId the tenant that is about to be resumed
     * @return the reason, in a sentence the caller of the provisioning API reads; empty when this guard
     *         has nothing against the resume
     */
    Optional<String> refusal(String tenantId);

}
