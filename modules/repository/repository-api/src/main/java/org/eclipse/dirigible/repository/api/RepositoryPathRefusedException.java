/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.repository.api;

/**
 * Thrown when a repository path leads outside the repository it is resolved in. The path is the
 * caller's input, so it is refused before any file is looked at; it is neither a missing resource
 * nor a failed read or write.
 */
public class RepositoryPathRefusedException extends RepositoryException {

    private static final long serialVersionUID = 1L;

    /**
     * Instantiates a refusal.
     *
     * @param message what was refused, without any location on the server
     */
    public RepositoryPathRefusedException(String message) {
        super(message);
    }
}
