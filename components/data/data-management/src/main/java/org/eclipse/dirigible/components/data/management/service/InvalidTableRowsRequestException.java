/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.management.service;

/**
 * A row request that names something the database does not have, or carries no value it needs. Its
 * message is a sentence written for the developer who made the request - unlike the text of any
 * other exception, it may be shown to them.
 */
public class InvalidTableRowsRequestException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Instantiates a new invalid table rows request exception.
     *
     * @param message the sentence for the developer
     */
    public InvalidTableRowsRequestException(String message) {
        super(message);
    }

    /**
     * Instantiates a new invalid table rows request exception.
     *
     * @param message the sentence for the developer
     * @param cause the failure that revealed it, for the log
     */
    public InvalidTableRowsRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}
