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

import java.util.Collections;
import java.util.Map;

import org.eclipse.dirigible.components.base.i18n.CatalogMessages;
import org.springframework.http.HttpStatus;

/**
 * A request a person made that the platform refuses (dirigible #8856): an invalid value
 * ({@code 400}) or a move a business rule does not allow ({@code 409}). It is the only way a
 * platform endpoint answers a refusal a person reads - never a {@code ResponseStatusException} with
 * an English literal or an exception's message.
 *
 * <p>
 * A refusal names its sentence by a catalog key - {@code application-core:refusals.<area>.<name>},
 * in {@code application-core/i18n/<locale>/refusals.json} - and carries the sentence's English text
 * and its placeholder values. The {@link RefusalExceptionHandler} answers it in the request's
 * language with the platform's error body ({@link RefusalBody}); {@link #getMessage()} is the
 * English sentence, for the log.
 *
 * <p>
 * A missing role is a {@code 403}, not a refusal, and a technical failure is a {@code 500} logged
 * with its stack trace: neither carries a catalog key, and their text never reaches the person.
 */
public final class Refusal extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** {@code 400} or {@code 409}. */
    private final HttpStatus status;

    /** The sentence's fully qualified catalog key. */
    private final String messageKey;

    /** The sentence in the default language, with its placeholders. */
    private final String text;

    /** The placeholder values, by placeholder name. */
    private final transient Map<String, Object> messageParams;

    /** The input the refusal is about, or {@code null}. */
    private final String field;

    private Refusal(HttpStatus status, String messageKey, String text, Map<String, Object> messageParams, String field, Throwable cause) {
        super(CatalogMessages.interpolate(text, messageParams, CatalogMessages.DEFAULT_LANGUAGE), cause);
        this.status = status;
        this.messageKey = messageKey;
        this.text = text;
        this.messageParams = Collections.unmodifiableMap(messageParams);
        this.field = field;
    }

    /**
     * An invalid value: answered {@code 400 Bad Request}.
     *
     * @param messageKey the sentence's fully qualified catalog key
     * @param text the sentence in the default language, with {@code {name}} placeholders
     * @param params the placeholder values, as alternating name and value
     * @return the refusal to throw
     */
    public static Refusal badRequest(String messageKey, String text, Object... params) {
        return new Refusal(HttpStatus.BAD_REQUEST, messageKey, text, CatalogMessages.params(params), null, null);
    }

    /**
     * A move a business rule does not allow in the current state: answered {@code 409 Conflict} - also
     * when the person has the role, but the rule refuses this record to them.
     *
     * @param messageKey the sentence's fully qualified catalog key
     * @param text the sentence in the default language, with {@code {name}} placeholders
     * @param params the placeholder values, as alternating name and value
     * @return the refusal to throw
     */
    public static Refusal conflict(String messageKey, String text, Object... params) {
        return new Refusal(HttpStatus.CONFLICT, messageKey, text, CatalogMessages.params(params), null, null);
    }

    /**
     * A placeholder value that is itself a label from a catalog - a document's or an action's name in
     * the module that generated it - translated into the language the sentence is answered in.
     *
     * @param key the label's fully qualified catalog key, or {@code null} when it has none
     * @param text the label in the default language
     * @return the value to pass as a placeholder
     */
    public static Label label(String key, String text) {
        return new Label(key, text);
    }

    /**
     * A placeholder value translated with its sentence: the label's catalog key and its default text.
     *
     * @param key the label's fully qualified catalog key, or {@code null} when it has none
     * @param text the label in the default language
     */
    public record Label(String key, String text) {

        /** The default text - what the English sentence and the log read. */
        @Override
        public String toString() {
            return text;
        }
    }

    /**
     * This refusal about one input, so a form marks it whatever language the sentence is in.
     *
     * @param inputName the input's name, as the request named it
     * @return the refusal, about that input
     */
    public Refusal about(String inputName) {
        return new Refusal(status, messageKey, text, messageParams, inputName, getCause());
    }

    /**
     * This refusal with the failure that revealed it, for the log - never for the body.
     *
     * @param cause the failure
     * @return the refusal, with its cause
     */
    public Refusal causedBy(Throwable cause) {
        return new Refusal(status, messageKey, text, messageParams, field, cause);
    }

    /**
     * The status the refusal is answered with.
     *
     * @return {@code 400} or {@code 409}
     */
    public HttpStatus getStatus() {
        return status;
    }

    /**
     * The sentence's fully qualified catalog key.
     *
     * @return the key
     */
    public String getMessageKey() {
        return messageKey;
    }

    /**
     * The sentence in the default language, before interpolation.
     *
     * @return the text
     */
    public String getText() {
        return text;
    }

    /**
     * The placeholder values, by placeholder name.
     *
     * @return the values, never {@code null}
     */
    public Map<String, Object> getMessageParams() {
        return messageParams;
    }

    /**
     * The input the refusal is about.
     *
     * @return the input's name, or {@code null} when it is about no single one
     */
    public String getField() {
        return field;
    }
}
