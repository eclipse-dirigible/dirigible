/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.refusal;

import java.util.Map;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Answers every platform endpoint's {@link Refusal} with the refusal body in the request's language
 * (dirigible #8856). It runs before an endpoint's own advice, so a refusal reads the same wherever
 * it was raised.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class RefusalExceptionHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(RefusalExceptionHandler.class);

    private final RefusalMessages messages;

    RefusalExceptionHandler(RefusalMessages messages) {
        this.messages = messages;
    }

    /**
     * Renders a refusal.
     *
     * @param refusal the refusal
     * @param request the request it answers
     * @return the refusal body
     */
    @ExceptionHandler(Refusal.class)
    ResponseEntity<Map<String, Object>> handle(Refusal refusal, HttpServletRequest request) {
        LOGGER.debug("Refused [{} {}] with {}: {}", request.getMethod(), LogSanitizer.sanitize(request.getRequestURI()),
                refusal.getStatus(), LogSanitizer.sanitize(refusal.getMessage()), refusal);
        return ResponseEntity.status(refusal.getStatus())
                             .contentType(MediaType.APPLICATION_JSON)
                             .body(messages.body(refusal, request));
    }
}
