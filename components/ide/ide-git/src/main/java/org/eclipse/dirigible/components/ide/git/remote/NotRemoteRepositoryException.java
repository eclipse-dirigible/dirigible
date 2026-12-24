/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.git.remote;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Thrown when a git operation of the IDE is asked to use a repository address that is not a remote
 * one. The address is the caller's input, so an endpoint answers it with {@code 400 Bad Request}
 * and this message.
 */
@ResponseStatus(HttpStatus.BAD_REQUEST)
public class NotRemoteRepositoryException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Instantiates a new exception. The message does not repeat the address, which may carry a
     * password.
     *
     * @param what what the refused address is, as the start of the sentence
     */
    NotRemoteRepositoryException(String what) {
        super(what + " must be the address of a remote git repository: https://, http://, ssh:// or git:// with a host, or user@host:path");
    }
}
