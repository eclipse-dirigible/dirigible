/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.endpoint;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.eclipse.dirigible.components.base.refusal.RefusalBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * Recognises a client-side business validation - the {@code ValidationException} a generated
 * repository's {@code checks:} gate, a capacity guard or hand-written domain logic raises - in the
 * failure a BPM operation came back with, so the endpoint can answer the person who acted with the
 * authored message instead of a 500.
 *
 * <p>
 * Matched by class NAME rather than {@code instanceof}: {@code
 * org.eclipse.dirigible.sdk.db.ValidationException} lives in {@code api-modules-java}, which this
 * module cannot depend on - the cycle engine-bpm-flowable -&gt; engine-java -&gt; api-modules-java
 * -&gt; api-bpm -&gt; engine-bpm-flowable is the same reason the Java call delegate resolves client
 * classes reflectively. The cause chain is walked because Flowable wraps a delegate's failure on
 * its way out of the command.
 *
 * <p>
 * The validation's message is already in the request's language (the client resolved it from its
 * catalog), so it is answered as it is, in the platform's refusal body (dirigible #8856) with the
 * key, the parameters and the field it carries - {@code 409} for the SDK's
 * {@code ConflictException}, {@code 400} for any other validation, as a generated controller
 * answers them.
 *
 * @param status the status the validation is answered with
 * @param message the validation's message, in the request's language
 * @param messageKey the catalog key the message was resolved from, or {@code null}
 * @param messageParams the placeholder values, or {@code null}
 * @param field the property the validation is about, or {@code null}
 */
record ClientValidationFailure(HttpStatus status, String message, String messageKey, Map<String, Object> messageParams, String field) {

    /** The client SDK's business-validation exception, matched by name. */
    private static final String VALIDATION_EXCEPTION = "org.eclipse.dirigible.sdk.db.ValidationException";

    /** The client SDK's refusal of a move the record's state does not allow, matched by name. */
    private static final String CONFLICT_EXCEPTION = "org.eclipse.dirigible.sdk.db.ConflictException";

    private static final Logger LOGGER = LoggerFactory.getLogger(ClientValidationFailure.class);

    /**
     * The client-side validation in the failure's cause chain.
     *
     * @param failure the exception the operation failed with, may be {@code null}
     * @return the validation, or empty when the failure is not a client validation (or carries no
     *         message - a blank rejection tells the user nothing, so it stays a server fault with its
     *         stack trace)
     */
    static Optional<ClientValidationFailure> of(Throwable failure) {
        Set<Throwable> seen = new HashSet<>();
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            String message = cause.getMessage();
            if (isA(cause.getClass(), VALIDATION_EXCEPTION) && message != null && !message.isBlank()) {
                HttpStatus status = isA(cause.getClass(), CONFLICT_EXCEPTION) ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST;
                Object messageKey = property(cause, "getMessageKey");
                Object messageParams = property(cause, "getMessageParams");
                Object field = property(cause, "getField");
                return Optional.of(new ClientValidationFailure(status, message, messageKey instanceof String key ? key : null,
                        messageParams instanceof Map<?, ?> params ? named(params) : null, field instanceof String name ? name : null));
            }
        }
        return Optional.empty();
    }

    /**
     * The answer to the person who acted.
     *
     * @return the refusal body, with the validation's status
     */
    ResponseEntity<Map<String, Object>> answer() {
        return ResponseEntity.status(status)
                             .contentType(MediaType.APPLICATION_JSON)
                             .body(RefusalBody.of(status, message, messageKey, messageParams, field));
    }

    /** Whether the type - or any of its supertypes - is the named class. */
    private static boolean isA(Class<?> type, String className) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (className.equals(current.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * A property of the validation, read through its public getter. A validation without it - an SDK
     * that predates the key and the field - answers its message alone.
     */
    private static Object property(Throwable validation, String getter) {
        try {
            Method method = validation.getClass()
                                      .getMethod(getter);
            return method.invoke(validation);
        } catch (ReflectiveOperationException ex) {
            LOGGER.debug("The validation [{}] has no readable [{}]", validation.getClass()
                                                                               .getName(),
                    getter, ex);
            return null;
        }
    }

    private static Map<String, Object> named(Map<?, ?> params) {
        Map<String, Object> named = new LinkedHashMap<>();
        params.forEach((name, value) -> named.put(String.valueOf(name), value));
        return named;
    }
}
