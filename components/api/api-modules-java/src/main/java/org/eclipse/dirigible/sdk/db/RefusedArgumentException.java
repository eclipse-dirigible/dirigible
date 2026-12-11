/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An argument the SDK refuses with a sentence of the platform catalog (dirigible #9276) - a file an
 * import reader cannot read, a value an export writer cannot write exactly. It stays an
 * {@link IllegalArgumentException}, the contract of the readers and writers, and carries the
 * sentence's key and parameters beside its message, which is resolved in the reader's language, so
 * the generated code that answers it passes them on ({@link #toRefusal()}).
 */
public class RefusedArgumentException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /** The fully qualified translation key the message was resolved from. */
    private final String messageKey;

    /** The values interpolated into the message's placeholders, by placeholder name. */
    private final transient Map<String, Object> messageParams;

    private RefusedArgumentException(String message, String messageKey, Map<String, Object> messageParams) {
        super(message);
        this.messageKey = messageKey;
        this.messageParams = Collections.unmodifiableMap(new LinkedHashMap<>(messageParams));
    }

    /**
     * Refuses with a sentence of the platform catalog ({@code application-core:generated.checks}),
     * resolved in the reader's language.
     *
     * @param key the sentence's key under {@code checks}
     * @param text the default-language text
     * @param params the placeholder values, as alternating name and value
     * @return the exception to throw
     */
    public static RefusedArgumentException platform(String key, String text, Object... params) {
        String messageKey = CheckMessages.PLATFORM_CATALOG + ".checks." + key;
        return new RefusedArgumentException(CheckMessages.message(messageKey, text, params), messageKey, CheckMessages.params(params));
    }

    /**
     * Records the failure the refusal reports, for the log.
     *
     * @param cause the failure
     * @return this refusal
     */
    public RefusedArgumentException causedBy(Throwable cause) {
        initCause(cause);
        return this;
    }

    /**
     * The translation key the message was resolved from.
     *
     * @return the fully qualified key
     */
    public String getMessageKey() {
        return messageKey;
    }

    /**
     * The values interpolated into the message's placeholders.
     *
     * @return placeholder name to value; empty when there are none
     */
    public Map<String, Object> getMessageParams() {
        return messageParams == null ? Collections.emptyMap() : messageParams;
    }

    /**
     * The same refusal as a {@link ValidationException} - what a generated controller answers with its
     * key and parameters.
     *
     * @return the refusal
     */
    public ValidationException toRefusal() {
        return new ValidationException(getMessage(), messageKey, getMessageParams());
    }
}
