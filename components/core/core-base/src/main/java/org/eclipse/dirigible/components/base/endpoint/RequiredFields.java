/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.endpoint;

import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Refuses a request body that leaves a required field empty, with a 400 naming every such field.
 *
 * <p>
 * Without it the empty value reaches the persistence layer, which answers with a 500 whose message
 * is a constraint violation, an artefact-key failure or a null-id error - none of which names the
 * field the caller has to fill. Usage:
 *
 * <pre>{@code
 * RequiredFields.of()
 *               .field("name", parameter.getName())
 *               .field("url", parameter.getUrl())
 *               .check();
 * }</pre>
 */
public final class RequiredFields {

    private final List<String> missing = new ArrayList<>();

    private RequiredFields() {}

    /**
     * Starts a check.
     *
     * @return an empty check
     */
    public static RequiredFields of() {
        return new RequiredFields();
    }

    /**
     * Declares a required text field.
     *
     * @param name the field's name, as the caller sends it
     * @param value the value the caller sent
     * @return this check
     */
    public RequiredFields field(String name, String value) {
        if (value == null || value.isBlank()) {
            missing.add(name);
        }
        return this;
    }

    /**
     * Refuses the request when a declared field is empty.
     *
     * @throws ResponseStatusException 400, naming every empty field
     */
    public void check() {
        if (!missing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing required field(s): " + String.join(", ", missing));
        }
    }
}
