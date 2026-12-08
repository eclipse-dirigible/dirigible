/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.jobs.service;

import java.util.List;

/**
 * A trigger passed parameters the job artefact does not declare (dirigible #6729). An
 * {@link IllegalArgumentException}, as the SDK's {@code Scheduler.trigger} documents it, carrying
 * the undeclared names so the HTTP trigger can refuse them in the user's language (dirigible
 * #9060).
 */
public class UndeclaredJobParametersException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /** The parameters the job does not declare, sorted. */
    private final List<String> undeclared;

    /**
     * Creates the refusal of the undeclared parameters.
     *
     * @param job the job triggered
     * @param undeclared the parameters it does not declare, sorted
     * @param declared the parameters it declares
     */
    UndeclaredJobParametersException(String job, List<String> undeclared, Iterable<String> declared) {
        super("Job [" + job + "] does not declare the parameter(s) " + undeclared
                + ". A trigger may set only the parameters declared by the job artefact: " + declared);
        this.undeclared = List.copyOf(undeclared);
    }

    /**
     * The parameters the job does not declare.
     *
     * @return the names, sorted
     */
    public List<String> getUndeclared() {
        return undeclared;
    }
}
