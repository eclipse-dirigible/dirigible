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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Map;

/**
 * Reads a value posted as JSON - the answer to a generated action's {@code prompt:} input - as its
 * field's Java type (dirigible #9009). A value that is not of that type is refused naming the
 * field, with the sentence the platform answers a request body's value of the wrong type with: the
 * 400 the record's own controller answers when its body does not bind, never the parser's message
 * as a 500.
 */
public final class FieldValues {

    /** The platform catalog's sentence for a value that is not of its field's type (#8856). */
    public static final String INVALID_VALUE_KEY = "application-core:refusals.request.invalidValue";

    /** Its default-language text. */
    public static final String INVALID_VALUE_TEXT = "The value entered is not valid.";

    /** The platform catalog's sentence for a fraction where a whole number goes (#8178). */
    public static final String WHOLE_NUMBER_KEY = "application-core:refusals.request.wholeNumber";

    /** Its default-language text. */
    public static final String WHOLE_NUMBER_TEXT = "Enter a whole number.";

    private FieldValues() {}

    /**
     * The value as the field's type: a number as text or as a number, a boolean as itself or as
     * {@code true}/{@code false}, a date as ISO {@code yyyy-MM-dd} text, any scalar as text.
     *
     * @param <T> the field's type
     * @param raw the posted value, as JSON decodes it
     * @param type the field's type - {@code String}, {@code Integer}, {@code Long}, {@code BigDecimal},
     *        {@code Double}, {@code Boolean} or {@code LocalDate}
     * @param field the property, as the refusal names it
     * @return the value, {@code null} for {@code null}
     * @throws ValidationException when the value is not of the type - HTTP 400 naming the field
     */
    public static <T> T read(Object raw, Class<T> type, String field) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Map || raw instanceof Collection) {
            throw refusal(INVALID_VALUE_KEY, INVALID_VALUE_TEXT, field);
        }
        if (type == String.class) {
            return type.cast(String.valueOf(raw));
        }
        String text = raw.toString()
                         .trim();
        if (type == Boolean.class) {
            if (raw instanceof Boolean || "true".equalsIgnoreCase(text) || "false".equalsIgnoreCase(text)) {
                return type.cast(Boolean.valueOf(text));
            }
            throw refusal(INVALID_VALUE_KEY, INVALID_VALUE_TEXT, field);
        }
        if (type == LocalDate.class) {
            if (raw instanceof String) {
                try {
                    return type.cast(LocalDate.parse(text));
                } catch (DateTimeParseException e) {
                    // refused below
                }
            }
            throw refusal(INVALID_VALUE_KEY, INVALID_VALUE_TEXT, field);
        }
        BigDecimal number = raw instanceof Boolean ? null : number(text);
        if (number == null) {
            throw refusal(INVALID_VALUE_KEY, INVALID_VALUE_TEXT, field);
        }
        if (type == BigDecimal.class) {
            return type.cast(number);
        }
        if (type == Double.class) {
            double value = number.doubleValue();
            if (Double.isInfinite(value)) {
                throw refusal(INVALID_VALUE_KEY, INVALID_VALUE_TEXT, field);
            }
            return type.cast(value);
        }
        if (type != Integer.class && type != Long.class) {
            throw new IllegalArgumentException("A posted value cannot be read as " + type.getName());
        }
        if (number.stripTrailingZeros()
                  .scale() > 0) {
            throw refusal(WHOLE_NUMBER_KEY, WHOLE_NUMBER_TEXT, field);
        }
        try {
            return type == Integer.class ? type.cast(number.intValueExact()) : type.cast(number.longValueExact());
        } catch (ArithmeticException e) {
            throw refusal(INVALID_VALUE_KEY, INVALID_VALUE_TEXT, field);
        }
    }

    /** The text as a number, or {@code null} when it is none. */
    private static BigDecimal number(String text) {
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static ValidationException refusal(String key, String text, String field) {
        return CheckMessages.fieldRefusal(field, key, text);
    }
}
