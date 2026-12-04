/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.lsp.java.process;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Thrown when a Java language server is not started because the instance has no room for another
 * one: it already runs the most servers it allows, or the memory left does not fit one. The message
 * says which, for the editor and the caller.
 */
@ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
public class LanguageServerCapacityException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Instantiates a new exception.
     *
     * @param message why no server was started
     */
    public LanguageServerCapacityException(String message) {
        super(message);
    }
}
