/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** A listing scoped to the caller never serves every task; the operator's instance listing does. */
class TaskListingTypeTest {

    @Test
    void aCallerScopedListingServesTheCallersOwnTypes() {
        assertEquals(PrincipalType.ASSIGNEE, TaskListingType.callerScoped("assignee"));
        assertEquals(PrincipalType.CANDIDATE_GROUPS, TaskListingType.callerScoped("groups"));
        assertEquals(PrincipalType.ASSIGNEE, TaskListingType.callerScoped(null));
        assertEquals(PrincipalType.ASSIGNEE, TaskListingType.callerScoped("unknown"));
    }

    @Test
    void aCallerScopedListingRefusesAll() {
        Refusal refused = assertThrows(Refusal.class, () -> TaskListingType.callerScoped("all"));
        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertEquals("application-core:refusals.bpm.listingType", refused.getMessageKey());
        assertEquals("type", refused.getField());
    }

    @Test
    void theOperatorListingServesAll() {
        assertEquals(PrincipalType.ALL, TaskListingType.operator("all"));
        assertEquals(PrincipalType.ASSIGNEE, TaskListingType.operator(null));
    }
}
