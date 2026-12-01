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

import org.eclipse.dirigible.components.workspace.domain.WorkspacePaths;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Thrown when a Java language server is asked for a workspace the caller does not have. A language
 * server is only ever started over one of the caller's own existing workspaces.
 */
@ResponseStatus(HttpStatus.NOT_FOUND)
public class UnknownWorkspaceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Instantiates a new exception.
     *
     * @param workspace the workspace name the caller gave; the message repeats it with its control
     *        characters replaced
     */
    public UnknownWorkspaceException(String workspace) {
        super("Workspace [" + WorkspacePaths.printable(workspace) + "] does not exist");
    }
}
