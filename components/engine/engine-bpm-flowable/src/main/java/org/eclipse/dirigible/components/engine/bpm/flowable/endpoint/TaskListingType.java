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

import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Reads the {@code type} of a task listing request. The Inbox, open to every signed-in user,
 * answers the caller's own tasks - assigned to them, or offered to their groups; only the
 * operator's listings under {@code /bpm-processes} (behind the operator role gate) list every task
 * whoever it is addressed to.
 */
final class TaskListingType {

    private TaskListingType() {}

    /**
     * The type of a listing scoped to the caller: {@code assignee} or {@code groups}, an absent or
     * unknown type reading as {@code assignee}.
     *
     * @param type the requested type
     * @return the caller-scoped principal type
     * @throws ResponseStatusException 400 for {@code all}, which this listing does not serve
     */
    static PrincipalType callerScoped(String type) {
        PrincipalType principalType = operator(type);
        if (principalType == PrincipalType.ALL) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "This listing answers the caller's own tasks - type is assignee or groups; every task of an instance is listed by the process instance view");
        }
        return principalType;
    }

    /**
     * The type of an operator's listing: {@code assignee}, {@code groups} or {@code all}, an absent or
     * unknown type reading as {@code assignee}.
     *
     * @param type the requested type
     * @return the principal type
     */
    static PrincipalType operator(String type) {
        try {
            return PrincipalType.fromString(type);
        } catch (IllegalArgumentException e) {
            return PrincipalType.ASSIGNEE;
        }
    }
}
