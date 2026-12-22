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
 * Thrown when a write could not be committed because another writer changed or removed the same
 * rows while it was in progress - a row it had read was gone, or no longer what it read, by the
 * time it was written. Nothing of the write was kept: its transaction was rolled back whole. The
 * Java controller runtime maps it to HTTP {@code 409 Conflict} carrying the message, because the
 * request itself is sound and repeating it against the current state is what the caller should do.
 * The platform's own refusal ({@link #collided(Throwable)}) is a shared sentence resolved for the
 * request's language, and the REST error body carries its key (dirigible #9539).
 */
public class ConcurrentWriteException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * The key, under the platform catalog's {@code checks}, of the sentence refusing a write another
     * write collided with.
     */
    public static final String COLLIDED_KEY = "recordChangedConcurrently";

    /** The default-language sentence refusing a write another write collided with. */
    public static final String COLLIDED_TEXT =
            "The record was changed by another write while this one was in progress - nothing was saved; reload it and try again";

    /** The translation key the message was resolved from, or {@code null} for a literal message. */
    private final String messageKey;

    /** The values interpolated into the message's placeholders, by placeholder name. */
    private final transient Map<String, Object> messageParams;

    /**
     * Creates a concurrent-write exception.
     *
     * @param message the user-facing reason the write was refused
     * @param cause the persistence failure that detected the concurrent change
     */
    public ConcurrentWriteException(String message, Throwable cause) {
        this(message, null, null, cause);
    }

    /**
     * Creates a concurrent-write exception whose message was resolved from a translation catalog. The
     * REST error body carries the key and the parameters next to the resolved text, so a client can
     * render the message again in another language.
     *
     * @param message the user-facing reason, already resolved for the request's language
     * @param messageKey the fully qualified translation key
     * @param messageParams the placeholder values interpolated into the message, or {@code null}
     * @param cause the persistence failure that detected the concurrent change
     */
    public ConcurrentWriteException(String message, String messageKey, Map<String, Object> messageParams, Throwable cause) {
        super(message, cause);
        this.messageKey = messageKey;
        this.messageParams = messageParams == null || messageParams.isEmpty() ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(messageParams));
    }

    /**
     * The refusal of a write another write collided with, its message resolved for the request's
     * language.
     *
     * @param cause the persistence failure that detected the concurrent change
     * @return the exception to throw
     */
    public static ConcurrentWriteException collided(Throwable cause) {
        return collided(CheckMessages.language(), CheckMessages::readCatalog, cause);
    }

    /** The refusal of a collided write, resolved in a language through the given catalogs. */
    static ConcurrentWriteException collided(String language, CheckMessages.CatalogReader catalogs, Throwable cause) {
        String messageKey = CheckMessages.PLATFORM_CATALOG + ".checks." + COLLIDED_KEY;
        return new ConcurrentWriteException(CheckMessages.resolve(language, catalogs, messageKey, COLLIDED_TEXT, Map.of()), messageKey,
                null, cause);
    }

    /**
     * The translation key the message was resolved from.
     *
     * @return the fully qualified key, or {@code null} for a literal message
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
}
