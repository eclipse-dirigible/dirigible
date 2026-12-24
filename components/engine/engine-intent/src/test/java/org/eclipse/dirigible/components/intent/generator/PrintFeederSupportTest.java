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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.edm.CrossModelSupport;
import org.eclipse.dirigible.components.intent.generator.print.PrintIntentGenerator;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;

class PrintFeederSupportTest {

    private static final String INTENT = """
            name: sales
            uses:
              - { model: customers }
            entities:
              - name: SalesInvoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, documentTitle: true }
                  - { name: date, type: date }
                  - { name: total, type: decimal, aggregate: true }
                relations:
                  - { name: Status, kind: manyToOne, to: SalesInvoiceStatus }
                  - { name: Customer, kind: manyToOne, to: Customer, model: customers }
                  - { name: Region, kind: manyToOne, to: Region }
              - name: SalesInvoiceItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: quantity, type: decimal, required: true }
                relations:
                  - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                  - { name: Unit, kind: manyToOne, to: Unit }
                  - { name: Product, kind: manyToOne, to: Product, model: customers }
              - name: SalesInvoiceStatus
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Region
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: Country, kind: manyToOne, to: Country }
              - name: Country
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Unit
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
            """;

    private final IntentModel model = IntentParser.parse(INTENT);

    /** No repository → cross-model resolution falls back to convention (safe for a unit test). */
    private Map<String, Object> feeder() {
        IntentGenerationContext context = new IntentGenerationContext(model, "/proj", "proj", "workspace", "app", null);
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        List<Map<String, Object>> feeders =
                PrintFeederSupport.buildPrintFeeders(model, byName, IntentEntities.compositionParents(model), null, context);
        assertEquals(1, feeders.size(), "one feeder per document master");
        return feeders.get(0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void headerAndItemsAreProjected() {
        Map<String, Object> feeder = feeder();
        assertEquals("SalesInvoice", feeder.get("className"));
        assertEquals("SalesInvoice", feeder.get("entity"));

        List<Map<String, Object>> rootScalars = (List<Map<String, Object>>) feeder.get("rootScalars");
        Map<String, Boolean> rootByName = new java.util.LinkedHashMap<>();
        for (Map<String, Object> scalar : rootScalars) {
            rootByName.put((String) scalar.get("name"), (Boolean) scalar.get("date"));
        }
        assertTrue(rootByName.containsKey("Number"), "own field, PascalCased");
        assertTrue(rootByName.containsKey("Total"), "aggregate totals are still projected");
        assertFalse(rootByName.containsKey("Id"), "primary key is excluded");
        assertEquals(Boolean.TRUE, rootByName.get("Date"), "a date field is flagged so the feeder emits its ISO string");
        assertEquals(Boolean.FALSE, rootByName.get("Total"), "a numeric field is not flagged (money formatting stays with the binder)");

        assertEquals("SalesInvoiceItem", feeder.get("itemsEntity"));
        assertEquals("SalesInvoice", feeder.get("itemsFkProperty"), "the composition FK back to the master");
        List<Map<String, Object>> itemScalars = (List<Map<String, Object>>) feeder.get("itemScalars");
        List<String> itemNames = itemScalars.stream()
                                            .map(s -> (String) s.get("name"))
                                            .toList();
        assertTrue(itemNames.contains("Name") && itemNames.contains("Quantity"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sameModelRelationRecursesToDepthTwoAndCrossModelStopsAtOne() {
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) feeder().get("nodes");
        Map<String, Map<String, Object>> byVar = new java.util.LinkedHashMap<>();
        for (Map<String, Object> node : nodes) {
            byVar.put((String) node.get("entityVar"), node);
        }

        // A setting relation resolves to the shared Settings perspective.
        Map<String, Object> status = byVar.get("status");
        assertNotNull(status);
        assertEquals(Boolean.FALSE, status.get("crossModel"));
        assertEquals("Settings", status.get("perspective"));

        // Cross-model relation: depth-1, no descent; convention label field with no repository.
        Map<String, Object> customer = byVar.get("customer");
        assertNotNull(customer);
        assertEquals(Boolean.TRUE, customer.get("crossModel"));
        assertEquals("customers", customer.get("model"));
        assertEquals("Name", customer.get("labelField"));

        // Same-model relation descends one more hop (Region -> Country) in pre-order.
        Map<String, Object> region = byVar.get("region");
        Map<String, Object> country = byVar.get("country");
        assertNotNull(region);
        assertNotNull(country, "depth-2 same-model relation is walked");
        assertEquals("region", country.get("parentEntityVar"));
        assertEquals("regionMap", country.get("parentMapVar"));
        assertEquals("document", region.get("parentMapVar"));
        assertTrue(nodes.indexOf(region) < nodes.indexOf(country), "parent materialised before child");
    }

    /**
     * dirigible #6422: the owner's field list must NOT be baked into this project's feeder - it would
     * be a snapshot of another model's schema, and the day the owner retires a field the consumer's
     * committed gen/ stops compiling (taking the whole client-Java batch with it). Only same-model
     * nodes name their fields; a cross-model node carries none and the template copies the record
     * reflectively instead.
     */
    @Test
    @SuppressWarnings("unchecked")
    void crossModelNodeNamesNoFieldsOfTheOwner() {
        Map<String, Object> feeder = feeder();
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) feeder.get("nodes");
        Map<String, Map<String, Object>> byVar = new java.util.LinkedHashMap<>();
        for (Map<String, Object> node : nodes) {
            byVar.put((String) node.get("entityVar"), node);
        }

        List<Map<String, Object>> customerScalars = (List<Map<String, Object>>) byVar.get("customer")
                                                                                     .get("scalars");
        assertTrue(customerScalars.isEmpty(), "a cross-model node dereferences no named field of the owner");

        List<Map<String, Object>> regionScalars = (List<Map<String, Object>>) byVar.get("region")
                                                                                   .get("scalars");
        assertFalse(regionScalars.isEmpty(), "a same-model node still names its fields - it is regenerated with them");

        assertEquals(Boolean.TRUE, feeder.get("hasCrossModel"), "the reflective copy helper is emitted for this feeder");
    }

    /**
     * An items-table column must be able to render a line's to-one relation ({@code {{Unit}}} - "1
     * month") exactly as the header relations resolve: one node per item to-one, the composition
     * back-reference to the document excluded, same-model fields named / cross-model copied
     * reflectively, and the variables prefixed so a header relation of the same name cannot collide.
     */
    @Test
    @SuppressWarnings("unchecked")
    void itemToOneRelationsAreFedWithLabelAndFields() {
        Map<String, Object> feeder = feeder();
        List<Map<String, Object>> itemNodes = (List<Map<String, Object>>) feeder.get("itemNodes");
        Map<String, Map<String, Object>> byKey = new java.util.LinkedHashMap<>();
        for (Map<String, Object> node : itemNodes) {
            byKey.put((String) node.get("keyInParent"), node);
        }

        assertFalse(byKey.containsKey("SalesInvoice"), "the composition back-reference is the header, not an item lookup");

        Map<String, Object> unit = byKey.get("Unit");
        assertNotNull(unit, "a same-model item relation is fed");
        assertEquals(Boolean.FALSE, unit.get("crossModel"));
        assertEquals("Settings", unit.get("perspective"), "a setting target loads from the shared Settings perspective");
        assertEquals("Name", unit.get("labelField"));
        assertEquals("itemUnit", unit.get("entityVar"), "item variables are prefixed so header names cannot collide");
        List<Map<String, Object>> unitScalars = (List<Map<String, Object>>) unit.get("scalars");
        assertFalse(unitScalars.isEmpty(), "a same-model item node names its fields - {{Unit.Name}} descends");

        Map<String, Object> product = byKey.get("Product");
        assertNotNull(product, "a cross-model item relation is fed");
        assertEquals(Boolean.TRUE, product.get("crossModel"));
        assertEquals("customers", product.get("model"));
        assertTrue(((List<Map<String, Object>>) product.get("scalars")).isEmpty(),
                "a cross-model item node dereferences no named field of the owner (dirigible #6422)");
    }

    /** A document whose whole relation graph is local needs no reflective copy helper. */
    @Test
    void feederWithoutCrossModelRelationsSkipsTheHelper() {
        IntentModel local = IntentParser.parse("""
                name: sales
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: SalesInvoiceStatus }
                  - name: SalesInvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal, required: true }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                  - name: SalesInvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                """);
        List<Map<String, Object>> feeders = PrintFeederSupport.buildPrintFeeders(local, IntentEntities.byName(local),
                IntentEntities.compositionParents(local), null, TestContexts.context(local));
        assertEquals(Boolean.FALSE, feeders.get(0)
                                           .get("hasCrossModel"));
    }

    /**
     * dirigible #7752: <code>&#123;&#123;document.Customer.City.Name&#125;&#125;</code> needs the
     * cross-model record's own relations, and those must not be named in this model's feeder (that is
     * the #6422 snapshot again). So the generator emits NO node for them - the depth-1 node is only
     * flagged, and the hop is taken at runtime from what the owner's entity declares. The flag is the
     * depth bound: a relation of the document or of a line item, never a cross-model record met deeper.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aCrossModelRelationIsFlaggedForTheRuntimeHopAndNamesNothingOfTheOwner() {
        IntentModel deep = IntentParser.parse("""
                name: sales
                uses:
                  - { model: customers, project: customers }
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer, model: customers }
                      - { name: Template, kind: manyToOne, to: InvoiceTemplate }
                  - name: SalesInvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal, required: true }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                      - { name: Product, kind: manyToOne, to: Product, model: customers }
                      - { name: Unit, kind: manyToOne, to: Unit }
                  - name: InvoiceTemplate
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer, model: customers }
                  - name: Unit
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                """);
        Map<String, Object> feeder = PrintFeederSupport.buildPrintFeeders(deep, IntentEntities.byName(deep),
                IntentEntities.compositionParents(deep), null, new IntentGenerationContext(deep, "/proj", "proj", "workspace", "app", null))
                                                       .get(0);
        Map<String, Map<String, Object>> byVar = new java.util.LinkedHashMap<>();
        for (Map<String, Object> node : (List<Map<String, Object>>) feeder.get("nodes")) {
            byVar.put((String) node.get("entityVar"), node);
        }

        assertEquals(java.util.Set.of("customer", "template", "customer2"), byVar.keySet(),
                "no node is emitted for a relation of the owner's Customer - nothing of its relation graph is named");
        assertEquals(Boolean.TRUE, byVar.get("customer")
                                        .get("expandReferences"),
                "a cross-model relation of the document follows its record's references at runtime");
        assertEquals(Boolean.FALSE, byVar.get("template")
                                         .get("expandReferences"),
                "a same-model relation is a named node - nothing to discover");
        assertEquals(Boolean.FALSE, byVar.get("customer2")
                                         .get("expandReferences"),
                "a cross-model record met at depth 2 ends the walk - the depth stays bounded");

        Map<String, Map<String, Object>> itemsByKey = new java.util.LinkedHashMap<>();
        for (Map<String, Object> node : (List<Map<String, Object>>) feeder.get("itemNodes")) {
            itemsByKey.put((String) node.get("keyInParent"), node);
        }
        assertEquals(Boolean.TRUE, itemsByKey.get("Product")
                                             .get("expandReferences"),
                "a line item's cross-model relation gets the same hop");
        assertEquals(Boolean.FALSE, itemsByKey.get("Unit")
                                              .get("expandReferences"));
    }

    /**
     * dirigible #8609: an {@code audit: true} document prints who compiled it. The four columns are
     * injected by the EDM generator, not authored, so the feeder has to add them itself - under the
     * names the generated entity declares, the two timestamps flagged so they print as ISO strings.
     */
    @Test
    @SuppressWarnings("unchecked")
    void anAuditedDocumentCarriesItsAuditColumns() {
        Map<String, Boolean> audited = rootScalarsOf(true);
        assertEquals(Boolean.TRUE, audited.get("CreatedAt"));
        assertEquals(Boolean.FALSE, audited.get("CreatedBy"));
        assertEquals(Boolean.TRUE, audited.get("UpdatedAt"));
        assertEquals(Boolean.FALSE, audited.get("UpdatedBy"));
        assertEquals(List.of("Number", "CreatedAt", "CreatedBy", "UpdatedAt", "UpdatedBy"), List.copyOf(audited.keySet()),
                "after the document's own fields, each once");
    }

    @Test
    void aDocumentThatIsNotAuditedIsUnchanged() {
        assertEquals(List.of("Number"), List.copyOf(rootScalarsOf(false).keySet()));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Boolean> rootScalarsOf(boolean audit) {
        IntentModel bills = IntentParser.parse("""
                name: bills
                entities:
                  - name: Bill
                %s
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                  - name: BillItem
                    audit: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal, required: true }
                    relations:
                      - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
                """.formatted(audit ? "    audit: true" : ""));
        Map<String, Object> feeder = PrintFeederSupport
                                                       .buildPrintFeeders(bills, IntentEntities.byName(bills),
                                                               IntentEntities.compositionParents(bills), null, TestContexts.context(bills))
                                                       .get(0);
        Map<String, Boolean> scalars = new java.util.LinkedHashMap<>();
        for (Map<String, Object> scalar : (List<Map<String, Object>>) feeder.get("rootScalars")) {
            scalars.put((String) scalar.get("name"), (Boolean) scalar.get("date"));
        }
        List<String> itemScalars = ((List<Map<String, Object>>) feeder.get("itemScalars")).stream()
                                                                                          .map(scalar -> (String) scalar.get("name"))
                                                                                          .toList();
        assertEquals(List.of("Quantity"), itemScalars, "the audit columns are the document's - a line item stays as it was");
        return scalars;
    }

    /**
     * Without grants the endpoint demands the document's convention read gate, which its writers pass
     * too (#7921).
     */
    @Test
    void withoutGrantsTheFeederDemandsTheConventionReadGate() {
        assertEquals("proj.SalesInvoice.SalesInvoiceReadOnly,proj.SalesInvoice.SalesInvoiceFullAccess", feeder().get("readRoles"));
    }

    /**
     * Authored grants gate the endpoint, with the deployment's extra roles appended as the controller's
     * are (#7921).
     */
    @Test
    void authoredGrantsAndExtraRolesGateTheFeeder() {
        IntentModel local = IntentParser.parse("""
                name: sales
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: SalesInvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                permissions:
                  - { role: Viewer, can: [SalesInvoice:read] }
                  - { role: Clerk, can: [SalesInvoice:write] }
                """);
        IntentSettings settings =
                IntentSettings.parse("{\"access\": {\"extraRoles\": [\"Owner\"], \"extraRolesReadOnly\": [\"Auditor\"]}}");
        List<Map<String, Object>> feeders = PrintFeederSupport.buildPrintFeeders(local, IntentEntities.byName(local),
                IntentEntities.compositionParents(local), settings, TestContexts.context(local));
        assertEquals("Viewer,Clerk,Owner,Auditor", feeders.get(0)
                                                          .get("readRoles"));
    }

    /**
     * An exclusive grant keeps the deployment's extra roles off the print, as off the controller
     * (#8112).
     */
    @Test
    void anExclusiveGrantKeepsTheExtraRolesOffTheFeeder() {
        IntentModel local = IntentParser.parse("""
                name: payroll
                entities:
                  - name: Salary
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: SalaryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Salary, kind: manyToOne, to: Salary, composition: true, required: true }
                permissions:
                  - { role: Payroll, can: [Salary:write], exclusive: true }
                """);
        IntentSettings settings =
                IntentSettings.parse("{\"access\": {\"extraRoles\": [\"Owner\"], \"extraRolesReadOnly\": [\"Auditor\"]}}");
        List<Map<String, Object>> feeders = PrintFeederSupport.buildPrintFeeders(local, IntentEntities.byName(local),
                IntentEntities.compositionParents(local), settings, TestContexts.context(local));
        assertEquals("Payroll", feeders.get(0)
                                       .get("readRoles"));
    }

    /**
     * A feeder strips what a record it loads withholds from its caller - and only a feeder that loads
     * such a record says so, so one over entities without a {@code visibleTo:} field generates what it
     * always did.
     */
    @Test
    void onlyAFeederLoadingAWithheldFieldStripsItsPayload() {
        assertFalse(withholdsReads("{ name: name, type: string }"), "no visibleTo: anywhere - the feeder generates as before");
        assertTrue(withholdsReads("{ name: name, type: string, visibleTo: [Payroll] }"), "a withheld field of a record two relations away");
    }

    private static boolean withholdsReads(String regionName) {
        IntentModel local = IntentParser.parse("""
                name: sales
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: SalesInvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal, required: true }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: Region, kind: manyToOne, to: Region }
                  - name: Region
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - %s
                permissions:
                  - { role: Payroll, can: [SalesInvoice:write] }
                """.formatted(regionName));
        List<Map<String, Object>> feeders = PrintFeederSupport.buildPrintFeeders(local, IntentEntities.byName(local),
                IntentEntities.compositionParents(local), null, TestContexts.context(local));
        return Boolean.TRUE.equals(feeders.get(0)
                                          .get("withholdsReads"));
    }

    private static final String CROSS_MODEL_PRINT = """
            name: sales
            uses:
              - { model: customers, project: customers }
            entities:
              - name: SalesInvoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, documentTitle: true }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer, model: customers }
              - name: SalesInvoiceItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: decimal, required: true }
                relations:
                  - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                  - { name: Supplier, kind: manyToOne, to: Customer, model: customers }
            """;

    /** The owner model's Customer: a key, then the given string properties in their order. */
    private static IntentGenerationContext contextWithOwner(IntentModel model, String... properties) {
        String owner = """
                { "model": { "entities": [ { "name": "Customer", "dataName": "CUSTOMERS_CUSTOMER", "perspectiveName": "Customer",
                  "properties": [ { "name": "Id", "dataName": "CUSTOMER_ID", "dataType": "INTEGER", "dataPrimaryKey": "true" }%s ] } ] } }
                """.formatted(properties.length == 0 ? "" : ", " + String.join(", ", properties));
        IRepository repository = mock(IRepository.class);
        IResource missing = mock(IResource.class);
        when(missing.exists()).thenReturn(false);
        IResource resource = mock(IResource.class);
        when(resource.exists()).thenReturn(true);
        when(resource.getContent()).thenReturn(owner.getBytes(StandardCharsets.UTF_8));
        when(repository.getResource(anyString())).thenReturn(missing);
        when(repository.getResource("/users/admin/workspace/customers/customers.model")).thenReturn(resource);
        return TestContexts.context(model, repository, "/users/admin/workspace/sales", "app");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> crossModelFeeder(IntentGenerationContext context) {
        IntentModel sales = context.getModel();
        return PrintFeederSupport.buildPrintFeeders(sales, IntentEntities.byName(sales), IntentEntities.compositionParents(sales), null,
                context)
                                 .get(0);
    }

    @SuppressWarnings("unchecked")
    private static Object labelOf(Map<String, Object> feeder, String nodes) {
        return ((List<Map<String, Object>>) feeder.get(nodes)).get(0)
                                                              .get("labelField");
    }

    private static final String IBAN = "{ \"name\": \"Iban\", \"dataType\": \"VARCHAR\", \"sensitiveProperty\": \"true\" }";

    private static final String TAX_NUMBER =
            "{ \"name\": \"TaxNumber\", \"dataType\": \"VARCHAR\", \"roleRead\": \"customers.Customer.Payroll\" }";

    private static final String CITY = "{ \"name\": \"City\", \"dataType\": \"VARCHAR\" }";

    /**
     * A record of another model is labelled on the same rule as one of this model: a field its owner
     * marks {@code sensitive} or limits by {@code visibleTo} is never the first-string-field fallback,
     * on the header and on a line alike.
     */
    @Test
    void aCrossModelRelationIsNotLabelledByAFieldItsOwnerRestricts() {
        Map<String, Object> feeder = crossModelFeeder(contextWithOwner(IntentParser.parse(CROSS_MODEL_PRINT), IBAN, TAX_NUMBER, CITY));

        assertEquals("City", labelOf(feeder, "nodes"), "the first string field the owner does not restrict");
        assertEquals("City", labelOf(feeder, "itemNodes"));
    }

    /**
     * A target whose every string is restricted has no label: the feeder puts none, the scaffold omits
     * the relation and Generate says so - as for a target of this model.
     */
    @Test
    void aCrossModelTargetWithOnlyRestrictedTextHasNoLabel() {
        IntentModel sales = IntentParser.parse(CROSS_MODEL_PRINT);
        IntentGenerationContext context = contextWithOwner(sales, IBAN, TAX_NUMBER);
        Map<String, Object> feeder = crossModelFeeder(context);

        assertEquals("", labelOf(feeder, "nodes"));
        assertEquals("", labelOf(feeder, "itemNodes"));

        // the scaffold carries no placeholder the feeder would leave empty: neither the header's relation
        // nor the line's column
        Map<String, EntityIntent> byName = IntentEntities.byName(sales);
        String labelled = PrintIntentGenerator.buildTemplate(byName.get("SalesInvoice"), byName.get("SalesInvoiceItem"), byName);
        String unlabelled = PrintIntentGenerator.buildTemplate(
                byName.get("SalesInvoice"), byName.get("SalesInvoiceItem"), byName, relation -> !CrossModelSupport
                                                                                                                  .resolve(context,
                                                                                                                          sales.getUses()
                                                                                                                               .get(0),
                                                                                                                          relation.getTo())
                                                                                                                  .printLabelField()
                                                                                                                  .isEmpty());
        assertTrue(labelled.contains("Customer") && labelled.contains("Supplier"), labelled);
        assertFalse(unlabelled.contains("Customer") || unlabelled.contains("Supplier"), unlabelled);

        new PrintIntentGenerator().generate(context);
        assertEquals(2, context.getIssues()
                               .stream()
                               .filter(issue -> issue.contains("Customer has no label to print it by"))
                               .count(),
                "the header relation and the line's are both reported: " + context.getIssues());
    }

    /**
     * An authored name stays the label whatever its marks: that is what the author named the record by.
     */
    @Test
    void aCrossModelNameFieldStaysTheLabel() {
        Map<String, Object> feeder = crossModelFeeder(contextWithOwner(IntentParser.parse(CROSS_MODEL_PRINT), IBAN,
                "{ \"name\": \"Name\", \"dataType\": \"VARCHAR\", \"sensitiveProperty\": \"true\" }"));

        assertEquals("Name", labelOf(feeder, "nodes"));
    }

    /** A document of another model is labelled by its number before any other text, as in the views. */
    @Test
    void aCrossModelDocumentIsLabelledByItsNumber() {
        Map<String, Object> feeder = crossModelFeeder(contextWithOwner(IntentParser.parse(CROSS_MODEL_PRINT), CITY,
                "{ \"name\": \"Number\", \"dataType\": \"VARCHAR\", \"widgetType\": \"DOCUMENT_NUMBER\" }"));

        assertEquals("Number", labelOf(feeder, "nodes"));
    }

    /**
     * A feeder that reaches another model always strips its payload for the caller: what the owner
     * withholds - of the record itself, or of the records its own references lead to at runtime - is
     * not known when this model is generated, and may change after.
     */
    @Test
    void aFeederReachingAnotherModelAlwaysStripsItsPayload() {
        Map<String, Object> feeder = crossModelFeeder(contextWithOwner(IntentParser.parse(CROSS_MODEL_PRINT), CITY));

        assertEquals(Boolean.TRUE, feeder.get("withholdsReads"), "the owner restricts nothing today - its references may");
    }
}
