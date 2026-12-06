/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.http.request;

import java.util.Map;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.webmvc.error.DefaultErrorAttributes;
import org.springframework.web.ErrorResponse;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;

/**
 * Spring Boot's error body, with the request id (#7948) and without the text of a failure nobody
 * handled (#9097).
 *
 * <p>
 * {@code spring.web.error.include-message=always} is what brings a
 * {@code ResponseStatusException}'s reason to the caller (#6994), and it brought the message of any
 * exception a controller let through as well - a SQL statement, a column, a class name. Such a
 * failure is answered 500 with no {@code message}, and the log has it, with its stack trace and the
 * request id the body names. The IDE is the exception: its reader is the developer, who acts on the
 * message, so an IDE request keeps it (logged all the same). So is the Database shell, a staff
 * shell whose reader can already run any statement and troubleshoots from the message (#9124) - all
 * of {@code /services/data/} but the tenant export, which the tenant owner's Settings calls. A
 * failure the code answered on purpose is never touched - a {@link ErrorResponse} (a
 * {@code ResponseStatusException}, Spring's own 4xx), a refusal, a body built by the endpoint.
 */
class PlatformErrorAttributes extends DefaultErrorAttributes {

    private static final Logger LOGGER = LoggerFactory.getLogger(PlatformErrorAttributes.class);

    private static final String MESSAGE = "message";

    /** The path of the IDE's endpoints, whose failures keep their message for the developer. */
    private static final String IDE_PATH = "/" + BaseEndpoint.PREFIX_ENDPOINT_IDE;

    /** The path of the Database shell's endpoints, whose failures keep their message for the staff. */
    private static final String DATA_PATH = "/" + BaseEndpoint.PREFIX_ENDPOINT_DATA;

    /** The tenant export, under the data path but called by the tenant owner's Settings. */
    private static final String TENANT_EXPORT_PATH = DATA_PATH + "tenant-export";

    @Override
    public Map<String, Object> getErrorAttributes(WebRequest webRequest, ErrorAttributeOptions options) {
        Map<String, Object> attributes = super.getErrorAttributes(webRequest, options);
        Object requestId = webRequest.getAttribute(RequestIds.ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        if (requestId instanceof String id) {
            attributes.put(RequestIds.MDC_KEY, id);
        }
        // read from the request, not from the body: which attributes the body carries depends on the
        // options it is built with
        Throwable failure = unhandled(getError(webRequest));
        if (failure != null
                && webRequest.getAttribute(RequestDispatcher.ERROR_STATUS_CODE, RequestAttributes.SCOPE_REQUEST) instanceof Integer status
                && status >= 500) {
            String path = String.valueOf(webRequest.getAttribute(RequestDispatcher.ERROR_REQUEST_URI, RequestAttributes.SCOPE_REQUEST));
            LOGGER.error("Request [{}] to [{}] failed", LogSanitizer.sanitize(requestId), LogSanitizer.sanitize(path), failure);
            if (!keepsMessage(path)) {
                attributes.remove(MESSAGE);
            }
        }
        return attributes;
    }

    /**
     * Whether a failure of a request to this path keeps its message: the IDE's and the Database
     * shell's.
     *
     * @param path the path of the failed request
     * @return {@code true} when the reader troubleshoots from the message
     */
    private static boolean keepsMessage(String path) {
        return path.startsWith(IDE_PATH) || path.startsWith(DATA_PATH) && !path.startsWith(TENANT_EXPORT_PATH);
    }

    /**
     * The failure nobody answered on purpose, unwrapped from the servlet's envelope.
     *
     * @param error the error of the request
     * @return the failure, or {@code null} when there is none or the code answered it
     */
    private static Throwable unhandled(Throwable error) {
        Throwable failure = error;
        while (failure instanceof ServletException && failure.getCause() != null) {
            failure = failure.getCause();
        }
        return failure instanceof ErrorResponse ? null : failure;
    }
}
