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
 * A member of a tenant signed in, or the provisioning system's users snapshot reported one present
 * or removed - published, after the fact, by the module that keeps the tenant's users, and only
 * where that module is switched on. An application consumes it to keep a record per member (an
 * intent entity's {@code members:}); the erasure of a person is not one of these, it is a
 * {@link TenantUserForgetParticipant}.
 *
 * <p>
 * The email and the name are personal data: never log them unsanitized.
 *
 * @param kind what happened
 * @param tenantId the tenant
 * @param email the member's e-mail address, trimmed and lower-cased
 * @param name the member's display name (the identity token's name claim on a sign-in), or null
 */
public record TenantMemberEvent(Kind kind, String tenantId, String email, String name) {

    /** What happened. */
    public enum Kind {

        /** The member signed in to the tenant. */
        SIGN_IN,

        /** The users snapshot reports the member present (invited or assigned). */
        SNAPSHOT,

        /** The users snapshot reports the member removed. */
        REMOVED
    }
}
