/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.edm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.Map;

import org.eclipse.dirigible.components.ide.template.service.model.SchemaTemplateRendering;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The {@code Id} column of a multilingual entity's <code>&lt;TABLE&gt;_LANG</code> table and of a
 * historized entity's <code>&lt;TABLE&gt;_HISTORY</code> table holds the base row's key, so it is
 * typed as that key: a {@code long} key past the INTEGER range has its translations and its trail
 * (#9280).
 */
class SchemaRowKeyTypeTest {

    private static final String CITIES = """
            name: places
            entities:
              - name: City
                multilingual: true
                history: true
                fields:
                  - { name: id, type: %s, primaryKey: true }
                  - { name: name, type: string }
              - name: Region
                multilingual: true
                history: true
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
            """;

    @Test
    void aLongKeyTypesTheLanguageAndHistoryIdBigint() throws IOException {
        String schema = render("long");

        assertEquals("BIGINT", columnType(schema, "PLACES_CITY_LANG", "Id"));
        assertEquals("BIGINT", columnType(schema, "PLACES_CITY_HISTORY", "Id"));
        assertEquals("BIGINT", columnType(schema, "PLACES_CITY", "CITY_ID"), "the fixture must declare a BIGINT key");
        // Each table follows its own entity's key, and the sibling tables' own keys are untouched.
        assertEquals("INTEGER", columnType(schema, "PLACES_REGION_LANG", "Id"));
        assertEquals("INTEGER", columnType(schema, "PLACES_REGION_HISTORY", "Id"));
        assertEquals("INTEGER", columnType(schema, "PLACES_CITY_LANG", "GUID"));
        assertEquals("INTEGER", columnType(schema, "PLACES_CITY_HISTORY", "GUID"));
    }

    @Test
    void anIntegerKeyKeepsTheLanguageAndHistoryIdInteger() throws IOException {
        String schema = render("integer");

        assertEquals("INTEGER", columnType(schema, "PLACES_CITY_LANG", "Id"));
        assertEquals("INTEGER", columnType(schema, "PLACES_CITY_HISTORY", "Id"));
    }

    @SuppressWarnings("unchecked")
    private static String render(String keyType) throws IOException {
        Map<String, Object> model =
                (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(CITIES.formatted(keyType)), "places")
                                                        .get("model");
        return SchemaTemplateRendering.render(model, "places");
    }

    private static String columnType(String schema, String table, String column) {
        for (JsonElement structure : JsonParser.parseString(schema)
                                               .getAsJsonObject()
                                               .getAsJsonObject("schema")
                                               .getAsJsonArray("structures")) {
            JsonObject object = structure.getAsJsonObject();
            if (table.equals(object.get("name")
                                   .getAsString())) {
                for (JsonElement candidate : object.getAsJsonArray("columns")) {
                    JsonObject columnObject = candidate.getAsJsonObject();
                    if (column.equals(columnObject.get("name")
                                                  .getAsString())) {
                        return columnObject.get("type")
                                           .getAsString();
                    }
                }
                throw new AssertionError("No column [" + column + "] in [" + table + "]: " + object);
            }
        }
        throw new AssertionError("No [" + table + "] in the rendered schema: " + schema);
    }
}
