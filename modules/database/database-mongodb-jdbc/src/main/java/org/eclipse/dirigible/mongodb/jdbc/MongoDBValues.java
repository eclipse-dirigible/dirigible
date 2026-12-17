/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.mongodb.jdbc;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;

import org.bson.Document;
import org.bson.types.Decimal128;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Maps the values of a BSON document to what a JDBC consumer expects: a number is a number, a date
 * is a timestamp and a nested document or an array is JSON text. Everything else is handed out as
 * it is.
 */
final class MongoDBValues {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String WRAPPER_KEY = "v";

    private MongoDBValues() {}

    /**
     * Converts a value of a document.
     *
     * @param value the value as the driver decoded it, may be null
     * @return the JDBC value
     * @throws SQLException when a nested value cannot be written as JSON
     */
    static Object toJdbc(Object value) throws SQLException {
        if (value instanceof Decimal128 decimal) {
            // NaN and the infinities have no BigDecimal, their text is the only honest value
            return decimal.isFinite() ? decimal.bigDecimalValue() : decimal.toString();
        }
        if (value instanceof java.util.Date date) {
            return new Timestamp(date.getTime());
        }
        if (value instanceof Document document) {
            return toJson(document);
        }
        if (value instanceof List<?> list) {
            return toJson(new Document(WRAPPER_KEY, list), true);
        }
        return value;
    }

    private static String toJson(Document document) throws SQLException {
        return toJson(document, false);
    }

    /** Relaxed extended JSON, so a BSON-only type inside keeps its meaning, written compactly. */
    private static String toJson(Document document, boolean unwrap) throws SQLException {
        try {
            var tree = MAPPER.readTree(document.toJson());
            return MAPPER.writeValueAsString(unwrap ? tree.get(WRAPPER_KEY) : tree);
        } catch (JacksonException e) {
            throw new SQLException("A nested value could not be written as JSON", e);
        }
    }
}
