/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.document;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.springframework.http.HttpStatus;

/**
 * A print template operation the catalogue refuses, with the reason the caller maps to its answer.
 * A conflict or an invalid input carries the {@link Refusal} a person reads; a template that is not
 * there or a CMS grant that does not allow the operation carries only a message for the log.
 */
class PrintTemplateException extends Exception {

    private static final long serialVersionUID = 1L;

    /** Why an operation was refused. */
    enum Reason {
        /** The template, or the folder it would live in, does not exist. */
        NOT_FOUND,
        /** The operation contradicts the template's kind or state (a shipped version, the active one). */
        CONFLICT,
        /** A name, a language or a template's content is not acceptable. */
        INVALID,
        /** The caller's CMS access grants do not allow the operation on the template's path. */
        FORBIDDEN
    }

    private final Reason reason;

    /**
     * The refusal a person reads, {@code null} for {@link Reason#NOT_FOUND} and
     * {@link Reason#FORBIDDEN}.
     */
    private final transient Refusal refusal;

    /**
     * A template that is not there, or an operation the CMS access grants do not allow.
     *
     * @param reason {@link Reason#NOT_FOUND} or {@link Reason#FORBIDDEN}
     * @param message what was refused, for the log
     */
    PrintTemplateException(Reason reason, String message) {
        super(message);
        this.reason = reason;
        this.refusal = null;
    }

    /**
     * A refusal a person reads: a {@code 409} is a {@link Reason#CONFLICT}, a {@code 400} an
     * {@link Reason#INVALID} input.
     *
     * @param refusal the refusal
     */
    PrintTemplateException(Refusal refusal) {
        super(refusal.getMessage(), refusal.getCause());
        this.reason = refusal.getStatus() == HttpStatus.CONFLICT ? Reason.CONFLICT : Reason.INVALID;
        this.refusal = refusal;
    }

    Reason getReason() {
        return reason;
    }

    Refusal getRefusal() {
        return refusal;
    }
}
