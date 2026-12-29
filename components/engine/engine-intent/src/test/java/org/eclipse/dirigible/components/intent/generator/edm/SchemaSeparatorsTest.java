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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.ide.template.service.model.SchemaTemplateRendering;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * An entity without a table of its own - a report, a filter, a projection - writes nothing into the
 * schema, wherever the model lists it (#10009). Listed last, it used to leave the last table closed
 * with a comma before {@code ]}: a {@code null} structure that failed the whole {@code .schema}, so
 * no table of the project was created.
 */
class SchemaSeparatorsTest {

    /** One table and no relation: no foreign key follows the tables. */
    private static final String ONE_TABLE = """
            name: shop
            entities:
              - name: Item
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
            """;

    /** Two tables and a relation: a foreign key follows the tables. */
    private static final String RELATED_TABLES = """
            name: shop
            entities:
              - name: Category
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Item
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: Category, kind: manyToOne, to: Category }
            """;

    @ParameterizedTest
    @ValueSource(strings = {"REPORT", "FILTER", "PROJECTION"})
    void anEntityWithoutATableListedLastLeavesTheSchemaWhole(String type) throws IOException {
        List<JsonObject> structures = structures(render(ONE_TABLE, entityWithoutTable(type, null)));

        assertEquals(List.of("SHOP_ITEM"), names(structures));
    }

    @ParameterizedTest
    @ValueSource(strings = {"REPORT", "FILTER", "PROJECTION"})
    void anEntityWithoutATableListedLastLeavesTheForeignKeysWhole(String type) throws IOException {
        List<JsonObject> structures = structures(render(RELATED_TABLES, entityWithoutTable(type, null)));

        assertEquals(List.of("SHOP_CATEGORY", "SHOP_ITEM"), names(tables(structures)));
        assertEquals(1, structures.size() - tables(structures).size(), "the Item's foreign key to its Category: " + structures);
    }

    /**
     * An entity without a table owns no foreign key either, even when one of its properties names a
     * relation - the count of foreign keys the separators are decided by skips it too.
     */
    @ParameterizedTest
    @ValueSource(strings = {"REPORT", "FILTER", "PROJECTION"})
    void anEntityWithoutATableOwnsNoForeignKey(String type) throws IOException {
        List<JsonObject> structures = structures(render(ONE_TABLE, entityWithoutTable(type, "Item")));

        assertEquals(List.of("SHOP_ITEM"), names(structures));
    }

    /**
     * A relation to an entity without a table has nothing to reference: it writes no foreign key, which
     * used to be left half-written - no referenced table, a comma before its closing brace.
     */
    @ParameterizedTest
    @ValueSource(strings = {"REPORT", "FILTER"})
    @SuppressWarnings("unchecked")
    void aRelationToAnEntityWithoutATableWritesNoForeignKey(String type) throws IOException {
        Map<String, Object> model = (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(ONE_TABLE), "shop")
                                                                            .get("model");
        List<Map<String, Object>> entities = new ArrayList<>((List<Map<String, Object>>) model.get("entities"));
        Map<String, Object> target = entityWithoutTable(type, null);
        entities.add(0, target);
        Map<String, Object> relation = new LinkedHashMap<>();
        relation.put("name", "Last");
        relation.put("dataName", "ITEM_LAST");
        relation.put("dataType", "VARCHAR");
        relation.put("dataLength", "100");
        relation.put("relationshipName", "ITEM_LAST_" + type);
        relation.put("relationshipEntityName", target.get("name"));
        Map<String, Object> item = entities.get(1);
        List<Map<String, Object>> properties = new ArrayList<>((List<Map<String, Object>>) item.get("properties"));
        properties.add(relation);
        item.put("properties", properties);
        model.put("entities", entities);

        List<JsonObject> structures = structures(SchemaTemplateRendering.render(model, "shop"));

        assertEquals(List.of("SHOP_ITEM"), names(structures));
    }

    @SuppressWarnings("unchecked")
    private static String render(String intent, Map<String, Object> last) throws IOException {
        Map<String, Object> model = (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(intent), "shop")
                                                                            .get("model");
        List<Map<String, Object>> entities = new ArrayList<>((List<Map<String, Object>>) model.get("entities"));
        entities.add(last);
        model.put("entities", entities);
        return SchemaTemplateRendering.render(model, "shop");
    }

    /** An entity of the given type, its property naming a relation to {@code related} when given. */
    private static Map<String, Object> entityWithoutTable(String type, String related) {
        Map<String, Object> key = new LinkedHashMap<>();
        key.put("name", "Name");
        key.put("dataName", "NAME");
        key.put("dataType", "VARCHAR");
        key.put("dataLength", "100");
        key.put("dataPrimaryKey", "true");
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("name", "Last" + type.charAt(0) + type.substring(1)
                                                         .toLowerCase());
        entity.put("type", type);
        entity.put("dataName", "SHOP_LAST_" + type);
        List<Map<String, Object>> properties = new ArrayList<>(List.of(key));
        if (related != null) {
            Map<String, Object> relation = new LinkedHashMap<>();
            relation.put("name", related);
            relation.put("dataName", related.toUpperCase());
            relation.put("dataType", "INTEGER");
            relation.put("relationshipName", "Last" + type + "_" + related);
            relation.put("relationshipEntityName", related);
            properties.add(relation);
        }
        entity.put("properties", properties);
        return entity;
    }

    /** The schema's structures, each of which must be an object - a dangling comma reads as null. */
    private static List<JsonObject> structures(String schema) {
        List<JsonObject> structures = new ArrayList<>();
        for (JsonElement structure : JsonParser.parseString(schema)
                                               .getAsJsonObject()
                                               .getAsJsonObject("schema")
                                               .getAsJsonArray("structures")) {
            assertTrue(structure.isJsonObject(), "a structure that is not an object (a dangling comma?) in: " + schema);
            structures.add(structure.getAsJsonObject());
        }
        return structures;
    }

    private static List<JsonObject> tables(List<JsonObject> structures) {
        return structures.stream()
                         .filter(structure -> "TABLE".equals(structure.get("type")
                                                                      .getAsString()))
                         .toList();
    }

    private static List<String> names(List<JsonObject> structures) {
        return structures.stream()
                         .map(structure -> structure.get("name")
                                                    .getAsString())
                         .toList();
    }
}
