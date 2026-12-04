/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.workspace.domain;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Thrown when a workspace name, a project name or a path inside a project, as a caller gave it,
 * would resolve outside the caller's own workspace, project or folder. Every such value is the
 * caller's input, so an endpoint answers it with {@code 400 Bad Request} and this message.
 */
@ResponseStatus(HttpStatus.BAD_REQUEST)
public class InvalidWorkspacePathException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Instantiates a new exception.
     *
     * @param message what was refused, naming the value
     */
    public InvalidWorkspacePathException(String message) {
        super(message);
    }
}
