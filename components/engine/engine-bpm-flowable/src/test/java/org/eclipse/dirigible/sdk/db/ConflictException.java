/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

/**
 * A test-only stand-in for the client SDK's conflict refusal, under its real fully qualified name -
 * the name is the contract, as for {@link ValidationException}.
 */
public class ConflictException extends ValidationException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a conflict refusal.
     *
     * @param message the user-facing reason
     */
    public ConflictException(String message) {
        super(message);
    }
}
