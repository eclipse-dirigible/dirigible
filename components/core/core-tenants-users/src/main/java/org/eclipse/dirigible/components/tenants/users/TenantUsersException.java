/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.users;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.springframework.http.HttpStatus;

/**
 * A failure of the tenant users endpoints, with a machine-readable reason a page may react to. A
 * refusal a person reads (a {@code 400} or a {@code 409}) carries its {@link Refusal}, whose
 * sentence the server translates (#8856); any other status is answered with the page's own sentence
 * for it.
 */
class TenantUsersException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The status. */
    private final HttpStatus status;

    /** The reason. */
    private final String reason;

    /** The refusal a person reads, or null for a status that is not a refusal. */
    private final transient Refusal refusal;

    /**
     * Instantiates a failure that is not a refusal - a {@code 404} or a {@code 503}.
     *
     * @param status the status
     * @param reason the reason
     * @param message the explanation, for the log
     */
    TenantUsersException(HttpStatus status, String reason, String message) {
        this(status, reason, message, null);
    }

    private TenantUsersException(HttpStatus status, String reason, String message, Refusal refusal) {
        super(message);
        this.status = status;
        this.reason = reason;
        this.refusal = refusal;
    }

    /**
     * A refusal a person reads, answered with its translated sentence and the reason beside it.
     *
     * @param reason the reason
     * @param refusal the refusal
     * @return the exception to throw
     */
    static TenantUsersException refused(String reason, Refusal refusal) {
        return new TenantUsersException(refusal.getStatus(), reason, refusal.getMessage(), refusal);
    }

    HttpStatus status() {
        return status;
    }

    String reason() {
        return reason;
    }

    Refusal refusal() {
        return refusal;
    }
}
