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

import org.eclipse.dirigible.repository.api.RepositoryPathRefusedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Answers a repository path which leads outside the repository with a 400, whichever endpoint it
 * was given to: it is the caller's input that is wrong, not the server.
 */
@ControllerAdvice
class RepositoryPathRefusedExceptionHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(RepositoryPathRefusedExceptionHandler.class);

    /**
     * Answers the refusal through the standard error body.
     *
     * @param refused the refusal
     */
    @ExceptionHandler(RepositoryPathRefusedException.class)
    @ResponseStatus(code = HttpStatus.BAD_REQUEST, reason = "The path is not valid")
    void handle(RepositoryPathRefusedException refused) {
        LOGGER.warn("A repository path was refused", refused);
    }
}
