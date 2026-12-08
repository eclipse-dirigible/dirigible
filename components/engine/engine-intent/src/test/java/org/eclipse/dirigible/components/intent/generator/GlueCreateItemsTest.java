/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;

/**
 * An entity's {@code createItems:} block (issue #9194): a plain create naming a source document
 * copies its lines. The block is a create-from's {@code items:} mirror, so it is resolved through
 * the create-from's own descriptor - a cross-model source through {@code fromUses} included.
 */
class GlueCreateItemsTest {

    /** A protocol naming the bill it is about, and copying the bill's lines when it is created. */
    private static final String YAML = """
            name: vat
            entities:
              - name: Bill
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
              - name: BillItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: quantity, type: decimal }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
              - name: Protocol
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                relations:
                  - { name: Source, kind: manyToOne, to: Bill }
                createItems:
                  via: Source
                  from: BillItem
                  to: ProtocolItem
                  map:
                    name: name
                    quantity: quantity
                  defaults:
                    note: copied
              - name: ProtocolItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: quantity, type: decimal }
                  - { name: note, type: string }
                relations:
                  - { name: Protocol, kind: manyToOne, to: Protocol, composition: true, required: true }
            """;

    /** The same protocol in its own model, the bill owned by the purchasing model. */
    private static final String CROSS_MODEL = """
            name: vat
            uses:
              - { model: purchasing }
            entities:
              - name: Protocol
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, model: purchasing }
                createItems:
                  via: Bill
                  from: BillItem
                  to: ProtocolItem
                  map:
                    name: name
              - name: ProtocolItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: Protocol, kind: manyToOne, to: Protocol, composition: true, required: true }
            """;

    private static final String PURCHASING_MODEL = """
            {
              "model": {
                "entities": [
                  {
                    "name": "Bill",
                    "perspectiveName": "Bill",
                    "dataName": "PURCHASING_BILL",
                    "properties": [
                      { "name": "Id", "dataName": "ID", "dataType": "INTEGER", "dataPrimaryKey": "true" }
                    ]
                  },
                  {
                    "name": "BillItem",
                    "perspectiveName": "Bill",
                    "dataName": "PURCHASING_BILL_ITEM",
                    "properties": [
                      { "name": "Id", "dataName": "ID", "dataType": "INTEGER", "dataPrimaryKey": "true" },
                      { "name": "Name", "dataName": "NAME", "dataType": "VARCHAR" },
                      { "name": "Bill", "dataName": "BILL", "dataType": "INTEGER", "widgetType": "DROPDOWN",
                        "relationshipEntityName": "Bill" }
                    ]
                  }
                ]
              }
            }
            """;

    private static final String PROJECT_ROOT = "/users/admin/workspace/vat";

    @Test
    void theBlockIsTheCreateFromOfItsSourceDocumentWithTheHeadersForeignKey() {
        Map<String, Object> entry = createItems(YAML).get(0);

        assertEquals("ProtocolCreateItems", entry.get("className"));
        assertEquals("Bill", entry.get("fromEntity"));
        assertEquals("Protocol", entry.get("toEntity"));
        assertEquals("Source", entry.get("viaProperty"));
        assertEquals(true, entry.get("hasItems"));
        assertEquals("BillItem", entry.get("fromItemEntity"));
        assertEquals("ProtocolItem", entry.get("toItemEntity"));
        // The line's key to the document it belongs to, on both sides of the copy.
        assertEquals("Bill", entry.get("srcFkProperty"));
        assertEquals("Protocol", entry.get("toFkProperty"));
        List<Map<String, Object>> cells = GlueRendering.rendered(assignments(entry));
        assertEquals(List.of("Name", "Quantity", "Note"), cells.stream()
                                                               .map(cell -> cell.get("targetProp"))
                                                               .toList());
        assertEquals("srcItem.Name", cells.get(0)
                                          .get("expr"));
        assertEquals("\"copied\"", cells.get(2)
                                        .get("expr"));
    }

    @Test
    void theBlockAddsNothingToTheModelsOwnCreateFroms() {
        IntentModel model = IntentParser.parse(YAML);

        assertTrue(GlueIntentGenerator.buildGeneratesForTest(model)
                                      .isEmpty(),
                "a createItems block contributes no button and no generates entry");
    }

    @Test
    void aCrossModelSourceIsResolvedThroughFromUses() {
        IntentModel model = IntentParser.parse(CROSS_MODEL);
        IntentGenerationContext context = TestContexts.context(model, repositoryWithPurchasingModel(PURCHASING_MODEL), PROJECT_ROOT, "app");

        Map<String, Object> entry = GlueIntentGenerator.buildCreateItemsForTest(model, context)
                                                       .get(0);

        assertEquals(true, entry.get("crossModelSource"));
        assertEquals("purchasing", entry.get("fromModel"));
        assertEquals("Bill", entry.get("viaProperty"));
        assertEquals("BillItem", entry.get("fromItemEntity"));
    }

    @Test
    void aCrossModelSourceWithoutThatCollectionIsRefusedByName() {
        IntentModel model = IntentParser.parse(CROSS_MODEL);
        IntentGenerationContext context = TestContexts.context(model, repositoryWithPurchasingModel(
                PURCHASING_MODEL.replace("\"name\": \"Bill\", \"dataName\": \"BILL\"", "\"name\": \"Order\", \"dataName\": \"ORDER\"")),
                PROJECT_ROOT, "app");

        IntentValidationException failure =
                assertThrows(IntentValidationException.class, () -> GlueIntentGenerator.buildCreateItemsForTest(model, context));

        assertTrue(failure.getMessage()
                          .contains("entity [Protocol] createItems from [BillItem] of model [purchasing] is not a collection of [Bill]"),
                failure.getMessage());
    }

    @Test
    void aCrossModelMapNamingAMissingPropertyIsRefusedByName() {
        IntentModel model = IntentParser.parse(CROSS_MODEL.replace("name: name\n", "name: title\n"));
        IntentGenerationContext context = TestContexts.context(model, repositoryWithPurchasingModel(PURCHASING_MODEL), PROJECT_ROOT, "app");

        IntentValidationException failure =
                assertThrows(IntentValidationException.class, () -> GlueIntentGenerator.buildCreateItemsForTest(model, context));

        assertTrue(failure.getMessage()
                          .contains("createItems map source [title] is not a property of [BillItem] of model [purchasing]"),
                failure.getMessage());
    }

    @Test
    void aBootstrapPassWithoutTheSourceModelNamesNoHandler() {
        IntentModel model = IntentParser.parse(CROSS_MODEL);
        IntentGenerationContext context = TestContexts.bootstrapContext(model, repositoryWithPurchasingModel(null), PROJECT_ROOT);

        assertTrue(GlueIntentGenerator.buildCreateItemsForTest(model, context)
                                      .isEmpty());
        assertFalse(CreateItemsSupport.isGenerated(model.getEntities()
                                                        .get(0),
                model, context), "the controllers must not name a handler this pass does not generate");
    }

    private static List<Map<String, Object>> createItems(String yaml) {
        return GlueIntentGenerator.buildCreateItemsForTest(IntentParser.parse(yaml), null);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> assignments(Map<String, Object> entry) {
        return (List<Map<String, Object>>) entry.get("itemFieldAssignments");
    }

    private static IRepository repositoryWithPurchasingModel(String content) {
        IRepository repository = mock(IRepository.class);
        IResource missing = mock(IResource.class);
        when(missing.exists()).thenReturn(false);
        when(repository.getResource(anyString())).thenReturn(missing);
        if (content != null) {
            IResource owner = mock(IResource.class);
            when(owner.exists()).thenReturn(true);
            when(owner.getContent()).thenReturn(content.getBytes(StandardCharsets.UTF_8));
            when(repository.getResource("/users/admin/workspace/purchasing/purchasing.model")).thenReturn(owner);
        }
        return repository;
    }
}
