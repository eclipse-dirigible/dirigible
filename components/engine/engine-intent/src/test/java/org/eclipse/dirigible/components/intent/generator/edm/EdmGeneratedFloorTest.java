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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.ide.template.service.model.SchemaTemplateRendering;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A generated key's floor ({@code generated: { from: N }}, dirigible #9275) reaches the identity
 * column of the rendered {@code .schema} as its {@code identityStart}, the value the table's
 * identity starts at and a seed import never restarts it below.
 */
class EdmGeneratedFloorTest {

    private static final String CITIES = """
            name: places
            entities:
              - name: City
                fields:
                  - { name: id, type: long, primaryKey: true, generated: { from: 1000000000000 } }
                  - { name: name, type: string }
              - name: Region
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
            """;

    @Test
    void theFloorIsCarriedByTheKeyProperty() {
        Map<String, Object> model = model();

        Map<String, Object> cityId = property(entity(model, "City"), "Id");
        assertEquals("true", cityId.get("dataAutoIncrement"));
        assertEquals("1000000000000", cityId.get("dataIdentityStart"));
        assertNull(property(entity(model, "Region"), "Id").get("dataIdentityStart"));
    }

    @Test
    void theSchemaStartsTheIdentityAtTheFloor() throws IOException {
        Map<String, Object> model = model();
        String schema = SchemaTemplateRendering.render(model, "places");

        JsonObject cityId = column(schema, (String) entity(model, "City").get("dataName"), "CITY_ID");
        assertTrue(cityId.get("identity")
                         .getAsBoolean());
        assertEquals(1_000_000_000_000L, cityId.get("identityStart")
                                               .getAsLong());
        assertFalse(column(schema, (String) entity(model, "Region").get("dataName"), "REGION_ID").has("identityStart"));
    }

    private static JsonObject column(String schema, String table, String name) {
        for (JsonElement structure : JsonParser.parseString(schema)
                                               .getAsJsonObject()
                                               .getAsJsonObject("schema")
                                               .getAsJsonArray("structures")) {
            JsonObject object = structure.getAsJsonObject();
            if (table.equals(object.get("name")
                                   .getAsString())) {
                for (JsonElement column : object.getAsJsonArray("columns")) {
                    if (name.equals(column.getAsJsonObject()
                                          .get("name")
                                          .getAsString())) {
                        return column.getAsJsonObject();
                    }
                }
            }
        }
        throw new AssertionError("No [" + table + "." + name + "] in the rendered schema: " + schema);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> model() {
        return (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(CITIES), "places")
                                                       .get("model");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> entity(Map<String, Object> model, String name) {
        return ((List<Map<String, Object>>) model.get("entities")).stream()
                                                                  .filter(entity -> name.equals(entity.get("name")))
                                                                  .findFirst()
                                                                  .orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> property(Map<String, Object> entity, String name) {
        return ((List<Map<String, Object>>) entity.get("properties")).stream()
                                                                     .filter(property -> name.equals(property.get("name")))
                                                                     .findFirst()
                                                                     .orElseThrow(() -> new AssertionError("no property [" + name + "]"));
    }
}
