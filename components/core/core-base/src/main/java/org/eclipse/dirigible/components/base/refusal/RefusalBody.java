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

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.dirigible.components.base.http.request.RequestIds;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

/**
 * The one error body a refusal is answered with, on the platform's endpoints and on a generated
 * application's controllers alike (dirigible #8856): {@code status}, {@code error} - the HTTP
 * reason phrase and nothing else - {@code message}, the sentence in the request's language,
 * {@code messageKey} and {@code messageParams} when it was resolved from a catalog, {@code field}
 * when it is about one input, and the {@code requestId} support asks for.
 */
public final class RefusalBody {

    private RefusalBody() {}

    /**
     * The body of a refusal.
     *
     * @param status the status it is answered with
     * @param message the sentence, in the request's language; {@code null} for a failure that is no
     *        refusal (a 500), whose text never reaches the body
     * @param messageKey the sentence's catalog key, or {@code null} for a sentence no catalog holds
     * @param messageParams the placeholder values, or {@code null}
     * @param field the input it is about, or {@code null}
     * @return the body, in a stable key order
     */
    public static Map<String, Object> of(HttpStatusCode status, String message, String messageKey, Map<String, Object> messageParams,
            String field) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status.value());
        HttpStatus known = HttpStatus.resolve(status.value());
        body.put("error", known == null ? String.valueOf(status.value()) : known.getReasonPhrase());
        if (message != null) {
            body.put("message", message);
        }
        if (messageKey != null) {
            body.put("messageKey", messageKey);
            body.put("messageParams", messageParams == null ? Map.of() : messageParams);
        }
        if (field != null) {
            body.put("field", field);
        }
        RequestIds.current()
                  .ifPresent(requestId -> body.put(RequestIds.MDC_KEY, requestId));
        return body;
    }
}
