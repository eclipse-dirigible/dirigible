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

import java.util.Map;

/**
 * A test-only stand-in for the client SDK's validation exception. It carries the same fully
 * qualified name because that name IS the contract this module matches on: it cannot depend on
 * {@code api-modules-java} (the cycle is documented on {@code ClientValidationFailure}), so the
 * real class is only ever seen through the client class loader at run time.
 */
public class ValidationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String messageKey;

    private final transient Map<String, Object> messageParams;

    private final String field;

    /**
     * Creates a validation exception.
     *
     * @param message the user-facing reason
     */
    public ValidationException(String message) {
        this(message, null, null, null);
    }

    /**
     * Creates a validation exception resolved from a catalog, about one property.
     *
     * @param message the user-facing reason
     * @param messageKey the catalog key
     * @param messageParams the placeholder values
     * @param field the property
     */
    public ValidationException(String message, String messageKey, Map<String, Object> messageParams, String field) {
        super(message);
        this.messageKey = messageKey;
        this.messageParams = messageParams;
        this.field = field;
    }

    /**
     * The catalog key.
     *
     * @return the key, or null
     */
    public String getMessageKey() {
        return messageKey;
    }

    /**
     * The placeholder values.
     *
     * @return the values, or null
     */
    public Map<String, Object> getMessageParams() {
        return messageParams;
    }

    /**
     * The property the refusal is about.
     *
     * @return the property, or null
     */
    public String getField() {
        return field;
    }
}
