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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;

/**
 * A descriptor whose generated class is handed a record's id names the type of that record's key
 * when it is a long (#9826), and names nothing for an integer key: such a descriptor is what it
 * was.
 */
class GlueRecordKeyTypeTest {

    private static final String DOCUMENT = """
            name: ledger
            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Invoice
                function: Document
                fields:
                  - { name: id, type: KEY, primaryKey: true, generated: true }
                  - { name: number, type: string, function: DocumentTitle, number: { series: Invoice, stampOn: issue } }
                  - { name: total, type: decimal }
                  - { name: paid, type: decimal }
                  - { name: date, type: date }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
              - name: InvoiceItem
                function: DocumentItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
              - name: InvoiceCopy
                function: Snapshot
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
              - name: Payment
                fields:
                  - { name: id, type: KEY, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                  - { name: date, type: date }
              - name: InvoicePayment
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                  - { name: Payment, kind: manyToOne, to: Payment, required: true }
              - name: Dispatch
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice }
            transitions:
              - { name: IssueInvoice, forEntity: Invoice, from: [1], setStatus: 2 }
            generates:
              - { name: DispatchInvoice, from: Invoice, to: Dispatch, map: { Invoice: id } }
            settlements:
              - { name: autoSettle, junction: InvoicePayment, invoice: Invoice, payment: Payment, amount: amount,
                  total: total, paid: paid, pot: amount, order: date, status: Status, payableStatuses: [2] }
            """;

    private static final String FOREIGN_SOURCE = """
            name: notes
            uses:
              - { model: inventory }
            entities:
              - name: Note
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: GoodsIssue, kind: manyToOne, to: GoodsIssue, model: inventory }
            generates:
              - { name: NoteIssue, from: GoodsIssue, fromUses: inventory, to: Note, map: { GoodsIssue: id } }
            """;

    private static final String FOREIGN_PAYMENT = """
            name: notes
            uses:
              - { model: inventory }
            entities:
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal }
                  - { name: paid, type: decimal }
                  - { name: date, type: date }
              - name: InvoicePayment
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                  - { name: Payment, kind: manyToOne, to: GoodsIssue, model: inventory, required: true }
            settlements:
              - { name: autoSettle, junction: InvoicePayment, invoice: Invoice, payment: GoodsIssue, amount: amount,
                  total: total, paid: paid, pot: amount, order: date }
            """;

    private static final String OWNER_MODEL = """
            { "model": { "entities": [ { "name": "GoodsIssue", "perspectiveName": "GoodsIssue", "dataName": "GOODSISSUE",
              "properties": [ { "name": "Id", "dataName": "ID", "dataType": "KEY", "dataPrimaryKey": "true" } ] } ] } }
            """;

    @Test
    void aLongKeyIsNamedInEveryDescriptorThatIsHandedARecordsId() {
        assertEquals(Map.of("transition.recordKeyType", "long", "generate.fromKeyType", "long", "settlement.invoiceKeyType", "long",
                "settlement.paymentKeyType", "long", "numbering.masterKeyType", "long", "snapshot.masterKeyType", "long",
                "printFeeder.rootKeyType", "long"), keyTypes("long"));
    }

    @Test
    void anIntegerKeyIsNotNamedInAny() {
        assertEquals(Map.of(), keyTypes("integer"));
    }

    @Test
    void theKeyOfAnotherModelsSourceIsReadFromItsModel() {
        IntentModel model = IntentParser.parse(FOREIGN_SOURCE);
        assertEquals("long", GlueIntentGenerator.buildGeneratesForTest(model, ownerContext(model, "BIGINT"))
                                                .get(0)
                                                .get("fromKeyType"));
        assertFalse(GlueIntentGenerator.buildGeneratesForTest(model, ownerContext(model, "INTEGER"))
                                       .get(0)
                                       .containsKey("fromKeyType"));
    }

    @Test
    void theKeyOfAnotherModelsPaymentIsReadFromItsModel() {
        IntentModel model = IntentParser.parse(FOREIGN_PAYMENT);
        Map<String, Object> settlement = GlueIntentGenerator.buildSettlementListenersForTest(model, ownerContext(model, "BIGINT"))
                                                            .get(0);
        assertEquals("long", settlement.get("paymentKeyType"));
        assertFalse(settlement.containsKey("invoiceKeyType"));
        assertFalse(GlueIntentGenerator.buildSettlementListenersForTest(model, ownerContext(model, "INTEGER"))
                                       .get(0)
                                       .containsKey("paymentKeyType"));
    }

    /** The key types named over the document's descriptors, by collection and descriptor key. */
    private static Map<String, Object> keyTypes(String key) {
        IntentModel model = IntentParser.parse(DOCUMENT.replace("KEY", key));
        Map<String, String> parents = IntentEntities.compositionParents(model);
        Map<String, List<Map<String, Object>>> collections = new LinkedHashMap<>();
        collections.put("transition", GlueIntentGenerator.buildTransitionsForTest(model));
        collections.put("generate", GlueIntentGenerator.buildGeneratesForTest(model));
        collections.put("settlement", GlueIntentGenerator.buildSettlementListenersForTest(model));
        collections.put("numbering", NumberingSupport.buildNumbering(model, parents));
        collections.put("snapshot", SnapshotSupport.buildSnapshots(model, IntentEntities.byName(model), parents, null));
        collections.put("printFeeder",
                PrintFeederSupport.buildPrintFeeders(model, IntentEntities.byName(model), parents, null, TestContexts.context(model)));

        Map<String, Object> types = new LinkedHashMap<>();
        collections.forEach((collection, descriptors) -> {
            assertFalse(descriptors.isEmpty(), collection);
            descriptors.get(0)
                       .forEach((name, value) -> {
                           if (name.endsWith("KeyType")) {
                               types.put(collection + "." + name, value);
                           }
                       });
        });
        return types;
    }

    /** A context whose repository serves the owner's model, its key of the given type. */
    private static IntentGenerationContext ownerContext(IntentModel model, String keySqlType) {
        IResource missing = mock(IResource.class);
        IResource owner = mock(IResource.class);
        when(owner.exists()).thenReturn(true);
        when(owner.getContent()).thenReturn(OWNER_MODEL.replace("KEY", keySqlType)
                                                       .getBytes(StandardCharsets.UTF_8));
        IRepository repository = mock(IRepository.class);
        when(repository.getResource(anyString())).thenReturn(missing);
        when(repository.getResource("/users/admin/workspace/inventory/inventory.model")).thenReturn(owner);
        return TestContexts.context(model, repository, "/users/admin/workspace/notes", "app");
    }
}
