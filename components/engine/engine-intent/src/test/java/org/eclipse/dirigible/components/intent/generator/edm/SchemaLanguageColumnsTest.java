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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.ide.template.service.model.SchemaTemplateRendering;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A consumer in another model overlays a multilingual entity's columns from its
 * <code>&lt;TABLE&gt;_LANG</code> table by the list {@link CrossModelSupport#translatedProperties}
 * reads off the owner's {@code .model} - so that list must be exactly the language columns the
 * schema template emits, or the consumer's SQL names a column that does not exist and fails on
 * every run (#9161: a {@code kind: subset} key list).
 */
class SchemaLanguageColumnsTest {

    private static final String SCHEDULES = """
            name: schedules
            entities:
              - name: PayerType
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Schedule
                multilingual: true
                audit: true
                label: "{title}"
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string }
                  - { name: code, type: string, translatable: false }
                  - { name: amount, type: decimal }
                  # issued by the platform, never translated (#9614)
                  - { name: reference, type: uuid }
                  - { name: number, type: string, number: { series: Schedule } }
                relations:
                  - { name: payerTypes, kind: subset, to: PayerType }
            # a process started on create gives the entity ProcessId and ProcessIds (#9614)
            processes:
              - name: ScheduleReview
                trigger: { onCreate: Schedule }
                steps:
                  - { name: end, kind: end }
            """;

    @Test
    void aSubsetKeyListIsNotOverlaid() {
        Map<String, Object> schedule = entity(model(), "Schedule");

        assertEquals(Set.of("Title"), CrossModelSupport.translatedProperties(true, properties(schedule)));
    }

    /**
     * Every exclusion the schema template makes is exercised by one character-typed property that only
     * that exclusion keeps out of the language table - the subset, the {@code translatable: false} key
     * and the audit columns as the generator emits them, plus a string key, a string foreign key and a
     * calculated string added to the generated model. An exclusion either side gains alone fails it.
     * The platform-owned values - a uuid, a document number, the {@code label:} Name and the process
     * back-references - have no language column either (#9614).
     */
    @Test
    void theOverlayListIsTheLanguageTableTheSchemaTemplateEmits() throws IOException {
        Map<String, Object> model = model();
        Map<String, Object> schedule = entity(model, "Schedule");
        List<Map<String, Object>> properties = properties(schedule);
        properties.add(character("Reference", "SCHEDULE_REFERENCE", Map.of("dataPrimaryKey", true)));
        properties.add(character("Payer", "SCHEDULE_PAYER", Map.of("relationshipEntityName", "PayerType", "relationshipType", "ASSOCIATION",
                "relationshipCardinality", "1_n", "relationshipEntityPerspectiveName", "PayerType", "relationshipName", "Schedule_Payer")));
        properties.add(character("Summary", "SCHEDULE_SUMMARY", Map.of("isCalculatedProperty", true)));

        Set<String> overlaid = CrossModelSupport.translatedProperties(true, properties);

        assertEquals(languageColumns(SchemaTemplateRendering.render(model, "schedules"), schedule.get("dataName") + "_LANG"), overlaid);
        assertEquals(Set.of("Title"), overlaid, "the fixture must exercise the exclusions, not pass on an empty table");
        // The generated entity marks the same properties @Translatable: its repository joins exactly
        // these language columns (dirigible #9165).
        assertEquals(overlaid, translatableFields(SchemaTemplateRendering.renderEntity(model, "schedules", schedule)));
    }

    private static Set<String> translatableFields(String entityClass) {
        Set<String> fields = new LinkedHashSet<>();
        Matcher matcher = TRANSLATABLE_FIELD.matcher(entityClass);
        while (matcher.find()) {
            fields.add(matcher.group(1));
        }
        return fields;
    }

    /** A {@code @Translatable} annotation, then the declaration of the field it marks. */
    private static final Pattern TRANSLATABLE_FIELD =
            Pattern.compile("@org\\.eclipse\\.dirigible\\.sdk\\.db\\.Translatable\\s[^;]*?public \\S+ (\\w+);");

    private static Map<String, Object> character(String name, String dataName, Map<String, Object> marker) {
        Map<String, Object> property = new LinkedHashMap<>(marker);
        property.put("name", name);
        property.put("dataName", dataName);
        property.put("dataType", "VARCHAR");
        property.put("dataLength", "20");
        return property;
    }

    private static Set<String> languageColumns(String schema, String table) {
        for (JsonElement structure : JsonParser.parseString(schema)
                                               .getAsJsonObject()
                                               .getAsJsonObject("schema")
                                               .getAsJsonArray("structures")) {
            JsonObject object = structure.getAsJsonObject();
            if (table.equals(object.get("name")
                                   .getAsString())) {
                Set<String> columns = new LinkedHashSet<>();
                for (JsonElement column : object.getAsJsonArray("columns")) {
                    columns.add(column.getAsJsonObject()
                                      .get("name")
                                      .getAsString());
                }
                // The language table's own columns: its key, the base row's id and the language code.
                columns.removeAll(Set.of("GUID", "Id", "Language"));
                return columns;
            }
        }
        throw new AssertionError("No [" + table + "] in the rendered schema: " + schema);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> model() {
        return (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(SCHEDULES), "schedules")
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
    private static List<Map<String, Object>> properties(Map<String, Object> entity) {
        return (List<Map<String, Object>>) entity.get("properties");
    }
}
