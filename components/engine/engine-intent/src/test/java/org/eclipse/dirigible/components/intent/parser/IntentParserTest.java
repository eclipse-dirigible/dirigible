/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.CheckIntent;
import org.eclipse.dirigible.components.intent.model.CustomWidgetIntent;
import org.eclipse.dirigible.components.intent.model.DependsOnIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.NumberIntent;
import org.eclipse.dirigible.components.intent.model.OrderByIntent;
import org.eclipse.dirigible.components.intent.model.PeriodIntent;
import org.eclipse.dirigible.components.intent.model.PeriodLockIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.WidgetIntent;
import org.junit.jupiter.api.Test;

class IntentParserTest {

    private static final String HEAD = """
            name: lib
            entities:
              - name: Member
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string }
              - name: Loan
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: member, kind: manyToOne, to: Member }
            notifications:
              - name: loanUpdated
                event: { onUpdate: Loan }
                subject: "x"
            """;

    @Test
    void braceRecipientReportsACleanIssueInsteadOfA500() {
        // `to: {member.email}` is YAML flow-mapping (an object), not a string. The typed mapping used
        // to throw a raw Gson JsonSyntaxException (-> 500); it must now be a clean validation issue.
        String yaml = HEAD.stripTrailing() + "\n    to: {member.email}\n";
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("wrong type")),
                "a wrong-typed scalar should be reported as a validation issue, got: " + ex.getIssues());
    }

    @Test
    void bareOneHopRelationFieldRecipientParses() {
        // `to: member.email` (bare, no braces) is the supported one-hop relation.field recipient.
        String yaml = HEAD.stripTrailing() + "\n    to: member.email\n";
        IntentModel model = IntentParser.parse(yaml);
        assertEquals("member.email", model.getNotifications()
                                          .get(0)
                                          .getTo());
    }

    @Test
    void monthAndWeekAreAcceptedFieldTypesWhileAnUnknownTypeIsRejected() {
        String ok = """
                name: planning
                entities:
                  - name: Plan
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: period, type: month }
                      - { name: sprint, type: week }
                """;
        IntentModel model = IntentParser.parse(ok);
        assertEquals("month", model.getEntities()
                                   .get(0)
                                   .getFields()
                                   .get(1)
                                   .getType());
        assertEquals("week", model.getEntities()
                                  .get(0)
                                  .getFields()
                                  .get(2)
                                  .getType());

        String bad = ok.replace("type: month", "type: quarter");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(bad));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("unknown type")),
                "an unknown field type should still be rejected, got: " + ex.getIssues());
    }

    /** A series is partitioned by a LIST of to-one relations: one range per combination (#9322). */
    @Test
    void aNumberSeriesMayBePartitionedByAListOfRelations() {
        String yaml = """
                name: cash
                entities:
                  - name: CashDesk
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Kind
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: CashOrder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, number: { series: Cash Order, per: [CashDesk, Kind], stampOn: create } }
                    relations:
                      - { name: CashDesk, kind: manyToOne, to: CashDesk, required: true }
                      - { name: Kind, kind: manyToOne, to: Kind, required: true }
                """;
        assertEquals(List.of("CashDesk", "Kind"), numberOf(yaml).getPer());
        assertEquals(List.of(), numberOf(yaml.replace("per: [CashDesk, Kind], ", "")).getPer(), "no per is no partition");
        assertEquals(List.of(), numberOf(yaml.replace("per: [CashDesk, Kind]", "per: ''")).getPer(), "a blank per is no partition either");

        List<String> issues = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(yaml.replace("per: [CashDesk, Kind]", "per: [CashDesk, Missing, CashDesk]"))).getIssues();
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("number `per` [Missing] is not a to-one relation")),
                "every entry is checked: " + issues);
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("names [CashDesk] twice")),
                "a relation partitions once: " + issues);
    }

    private static NumberIntent numberOf(String yaml) {
        return IntentParser.parse(yaml)
                           .getEntities()
                           .get(2)
                           .getFields()
                           .get(1)
                           .getNumber();
    }

    @Test
    void firstClassNumberingParsesAndValidates() {
        String ok = """
                name: billing
                entities:
                  - name: Company
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                      - { name: number, type: string, number: { series: Sales Invoice, per: Company, stampOn: issue } }
                    relations:
                      - { name: Company, kind: manyToOne, to: Company }
                """;
        NumberIntent number = IntentParser.parse(ok)
                                          .getEntities()
                                          .get(1)
                                          .getFields()
                                          .get(2)
                                          .getNumber();
        // The intent references a series and (optionally) what partitions it - never how it looks.
        assertEquals("Sales Invoice", number.getSeries());
        assertEquals(List.of("Company"), number.getPer());
        assertEquals("issue", number.getStampOn());

        // number on a non-string field is rejected.
        String onDate = ok.replace("- { name: number, type: string, number:", "- { name: bad, type: date, number:");
        assertTrue(assertThrows(IntentValidationException.class, () -> IntentParser.parse(onDate)).getIssues()
                                                                                                  .stream()
                                                                                                  .anyMatch(i -> i.contains(
                                                                                                          "only a string field")),
                "number on a date field must be rejected");

        // an unknown stampOn is rejected.
        String badStamp = ok.replace("stampOn: issue", "stampOn: whenever");
        assertTrue(assertThrows(IntentValidationException.class, () -> IntentParser.parse(badStamp)).getIssues()
                                                                                                    .stream()
                                                                                                    .anyMatch(i -> i.contains("stampOn")),
                "an unknown stampOn must be rejected");

        // `per` must name a to-one RELATION: the partition identifies the record that owes the range
        // (typically the company), and a scalar would silently change partition when someone edits it.
        String badPer = ok.replace("per: Company", "per: date");
        assertTrue(assertThrows(IntentValidationException.class, () -> IntentParser.parse(badPer)).getIssues()
                                                                                                  .stream()
                                                                                                  .anyMatch(i -> i.contains(
                                                                                                          "number `per` [date] is not a to-one relation")),
                "a `per` that is not a to-one relation must be rejected");
    }

    /**
     * The removed number keys must fail LOUDLY on the raw YAML: the typed Gson mapping has no fields
     * for them, so without the raw-tree check an intent still carrying {@code format:} would parse
     * "successfully" and silently lose the author's shape.
     */
    @Test
    void removedNumberKeysAreRejectedLoudlyNotSilentlyDropped() {
        String template = """
                name: billing
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, number: { series: Sales Invoice%s } }
                """;

        String withFormat = template.formatted(", format: \"SI{seq:07}\"");
        assertTrue(assertThrows(IntentValidationException.class, () -> IntentParser.parse(withFormat)).getIssues()
                                                                                                      .stream()
                                                                                                      .anyMatch(i -> i.contains("`format`")
                                                                                                              && i.contains(".numbers")),
                "number `format` must be rejected pointing at the .numbers artefact");

        String withScope = template.formatted(", scope: { company: Company }");
        assertTrue(assertThrows(IntentValidationException.class, () -> IntentParser.parse(withScope)).getIssues()
                                                                                                     .stream()
                                                                                                     .anyMatch(i -> i.contains("`scope`")
                                                                                                             && i.contains("per:")),
                "number `scope` must be rejected pointing at `per:`");

        String withResetOn = template.formatted(", resetOn: year");
        assertTrue(assertThrows(IntentValidationException.class, () -> IntentParser.parse(withResetOn)).getIssues()
                                                                                                       .stream()
                                                                                                       .anyMatch(i -> i.contains(
                                                                                                               "`resetOn`")
                                                                                                               && i.contains("continuous")),
                "number `resetOn` must be rejected - sequences are continuous");
    }

    @Test
    void crossModelRelationParsesWhenModelIsDeclaredInUses() {
        String yaml = """
                name: customers
                uses:
                  - { model: countries }
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Country, kind: manyToOne, to: Country, model: countries }
                """;
        IntentModel model = IntentParser.parse(yaml);
        assertEquals("countries", model.getEntities()
                                       .get(0)
                                       .getRelations()
                                       .get(0)
                                       .getModel());
        assertTrue(model.getEntities()
                        .get(0)
                        .getRelations()
                        .get(0)
                        .isCrossModel());
    }

    @Test
    void crossModelRelationToUndeclaredModelIsRejected() {
        String yaml = """
                name: customers
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Country, kind: manyToOne, to: Country, model: countries }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("undeclared model")),
                "expected an undeclared-model issue, got: " + ex.getIssues());
    }

    @Test
    void crossModelCompositionIsRejected() {
        String yaml = """
                name: sales
                uses:
                  - { model: customers }
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer, model: customers, composition: true }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("cannot be a composition")),
                "expected a cross-model composition issue, got: " + ex.getIssues());
    }

    @Test
    void intraModelDanglingRelationTargetStillRejected() {
        String yaml = """
                name: lib
                entities:
                  - name: Loan
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: book, kind: manyToOne, to: Book }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("unknown entity")),
                "expected an unknown-entity issue, got: " + ex.getIssues());
    }

    @Test
    void uniqueAndCalculatedFieldAttributesParse() {
        String yaml = """
                name: sales
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: uuid, type: uuid, unique: true }
                      - { name: number, type: string, calculatedOnCreate: "java.util.UUID.randomUUID().toString()" }
                """;
        IntentModel model = IntentParser.parse(yaml);
        var fields = model.getEntities()
                          .get(0)
                          .getFields();
        assertTrue(fields.get(1)
                         .isUnique());
        assertTrue(fields.get(2)
                         .isCalculated());
    }

    /**
     * A calculated action on a to-one RELATION binds onto the model. This is a typed-mapping test on
     * purpose: the typed mapping is Gson, which drops an unknown key in silence, so before the
     * attribute existed on {@link org.eclipse.dirigible.components.intent.model.RelationIntent} an
     * intent could author this and lose it with every pipeline step green.
     */
    @Test
    void calculatedActionOnAToOneRelationParses() {
        String yaml = """
                name: shop
                entities:
                  - name: Company
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: Company, kind: manyToOne, to: Company, calculatedActionOnCreate: OrderCompanyAction }
                """;
        IntentModel model = IntentParser.parse(yaml);
        var relation = model.getEntities()
                            .get(1)
                            .getRelations()
                            .get(0);
        assertEquals("OrderCompanyAction", relation.getCalculatedActionOnCreate());
        assertTrue(relation.isCalculated());
    }

    @Test
    void calculatedActionOnACollectionRelationIsRejected() {
        String yaml = """
                name: shop
                entities:
                  - name: Company
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: Companies, kind: oneToMany, to: Company, calculatedActionOnCreate: OrderCompanyAction }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("FK column to assign")),
                "expected a to-one-only issue, got: " + ex.getIssues());
    }

    /** A shop model with the two canonical Depends-On shapes: a cascade and a scalar auto-populate. */
    private static final String DEPENDS_ON_HEAD = """
            name: shop
            entities:
              - name: Country
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: City
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: Country, kind: manyToOne, to: Country }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: Country, kind: manyToOne, to: Country }
            """;

    private static final String CONDITIONAL_DEPENDS_ON = """
            name: shop
            entities:
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: priceLevel, type: integer }
              - name: Product
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: wholesalePrice, type: decimal }
                  - { name: retailPrice, type: decimal }
              - name: SalesOrder
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
              - name: SalesOrderItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: price
                    type: decimal
                    dependsOn:
                      relation: Product
                      valueFrom:
                        by: SalesOrder.Customer.priceLevel
                        cases: { 1: wholesalePrice, 2: retailPrice }
                        default: retailPrice
                relations:
                  - { name: SalesOrder, kind: manyToOne, to: SalesOrder, composition: true, required: true }
                  - { name: Product, kind: manyToOne, to: Product }
            """;

    /**
     * The header-mediated trigger form (#6358): the line's discount defaults from a record the open
     * DOCUMENT points at (its customer), not from a relation of the line itself.
     */
    private static final String HEADER_MEDIATED_DEPENDS_ON = """
            name: shop
            entities:
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: standardDiscount, type: decimal }
              - name: Product
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: SalesOrder
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
              - name: SalesOrderItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: discount, type: decimal, dependsOn: { relation: SalesOrder.Customer, valueFrom: standardDiscount } }
                relations:
                  - { name: SalesOrder, kind: manyToOne, to: SalesOrder, composition: true, required: true }
                  - { name: Product, kind: manyToOne, to: Product }
            """;

    @Test
    void headerMediatedDependsOnParses() {
        IntentModel model = IntentParser.parse(HEADER_MEDIATED_DEPENDS_ON);
        var dependsOn = model.getEntities()
                             .get(3)
                             .getFields()
                             .get(1)
                             .getDependsOn();
        assertEquals("SalesOrder.Customer", dependsOn.getRelation());
        assertEquals("standardDiscount", dependsOn.getValueFrom());
    }

    @Test
    void headerMediatedDependsOnRequiresTheCompositionParentAsFirstSegment() {
        // Product is a plain to-one of the item, not the composition parent (the open document).
        String yaml = HEADER_MEDIATED_DEPENDS_ON.replace("relation: SalesOrder.Customer", "relation: Product.Customer");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("[Product] is not the composition parent relation of [SalesOrderItem]")),
                "expected a non-composition first segment issue, got: " + ex.getIssues());
    }

    @Test
    void headerMediatedDependsOnRejectsUnknownHeaderRelation() {
        String yaml = HEADER_MEDIATED_DEPENDS_ON.replace("relation: SalesOrder.Customer", "relation: SalesOrder.Supplier");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("[Supplier] is not a to-one relation of [SalesOrder]")),
                "expected an unknown header relation issue, got: " + ex.getIssues());
    }

    @Test
    void headerMediatedDependsOnValidatesValueFromAgainstTheHeaderRelationTarget() {
        String yaml = HEADER_MEDIATED_DEPENDS_ON.replace("valueFrom: standardDiscount", "valueFrom: nonsuchDiscount");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("valueFrom [nonsuchDiscount] is not a field or to-one relation of [Customer]")),
                "expected valueFrom to be resolved against the header relation's target, got: " + ex.getIssues());
    }

    @Test
    void headerMediatedDependsOnIsRejectedOnARelation() {
        // A header selection has no business filtering a line's own dropdown - fields only.
        String yaml = HEADER_MEDIATED_DEPENDS_ON.replace("- { name: Product, kind: manyToOne, to: Product }",
                "- { name: Product, kind: manyToOne, to: Product, dependsOn: { relation: SalesOrder.Customer, valueFrom: id } }");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("is supported on a field (auto-populate), not on a relation")),
                "expected a fields-only issue, got: " + ex.getIssues());
    }

    /**
     * The conditional valueFrom form (#6358): the copied trigger-target property is picked by a
     * classifier - here the open document header's customer price level (a header-started by-path).
     */
    @Test
    void conditionalDependsOnParses() {
        IntentModel model = IntentParser.parse(CONDITIONAL_DEPENDS_ON);
        var dependsOn = model.getEntities()
                             .get(3)
                             .getFields()
                             .get(1)
                             .getDependsOn();
        assertEquals(null, dependsOn.getValueFrom(), "the conditional form has no simple valueFrom string");
        assertEquals("SalesOrder.Customer.priceLevel", dependsOn.getValueFromConditional()
                                                                .get("by"));
    }

    @Test
    void conditionalDependsOnRejectsBadShapesAndPaths() {
        // missing cases + a foreign key in the map + a dangling by-path property + a bad case property
        String yaml = CONDITIONAL_DEPENDS_ON.replace("cases: { 1: wholesalePrice, 2: retailPrice }", "cases: { 1: nonsuchPrice }")
                                            .replace("by: SalesOrder.Customer.priceLevel", "by: SalesOrder.Customer.nonsuchLevel");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("cases [nonsuchPrice]")),
                "expected a bad case-property issue, got: " + ex.getIssues());
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("[nonsuchLevel] is not a field or to-one relation of [Customer]")),
                "expected a bad by-path issue, got: " + ex.getIssues());

        String unknownKey = CONDITIONAL_DEPENDS_ON.replace("default: retailPrice", "fallback: retailPrice");
        IntentValidationException ex2 = assertThrows(IntentValidationException.class, () -> IntentParser.parse(unknownKey));
        assertTrue(ex2.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("got [fallback]")),
                "expected an unknown-key issue, got: " + ex2.getIssues());
    }

    @Test
    void dependsOnCascadeAndAutoPopulateParse() {
        // filterBy/valueFrom reference the target's properties by their AUTHORED names (a field by its
        // lower-camel name, a relation by its declared name) - City's FK to Country is the relation
        // named `Country`.
        String yaml = DEPENDS_ON_HEAD.stripTrailing() + """

                      - { name: City, kind: manyToOne, to: City, dependsOn: { relation: Country, filterBy: Country } }
                """;
        IntentModel model = IntentParser.parse(yaml);
        var dependsOn = model.getEntities()
                             .get(2)
                             .getRelations()
                             .get(1)
                             .getDependsOn();
        assertEquals("Country", dependsOn.getRelation());
        assertEquals("Country", dependsOn.getFilterBy());
    }

    /** Country -> Region -> City, where only some countries have regions (#9619). */
    private static final String SEVERAL_TRIGGERS = """
            name: places
            entities:
              - name: Country
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Region
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: Country, kind: manyToOne, to: Country }
              - name: City
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: Country, kind: manyToOne, to: Country }
                  - { name: Region, kind: manyToOne, to: Region }
              - name: Address
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Country, kind: manyToOne, to: Country }
                  - { name: Region, kind: manyToOne, to: Region, dependsOn: { relation: Country, filterBy: Country } }
                  - name: City
                    kind: manyToOne
                    to: City
                    dependsOn:
                      - { relation: Country, filterBy: Country }
                      - { relation: Region, filterBy: Region }
            """;

    @Test
    void aRelationMayDependOnSeveralTriggers() {
        List<RelationIntent> relations = IntentParser.parse(SEVERAL_TRIGGERS)
                                                     .getEntities()
                                                     .get(3)
                                                     .getRelations();
        List<DependsOnIntent> city = relations.get(2)
                                              .getDependsOnTriggers();
        assertEquals(List.of("Country", "Region"), city.stream()
                                                       .map(DependsOnIntent::getRelation)
                                                       .toList());
        assertEquals("Region", city.get(1)
                                   .getFilterBy());
        assertEquals("Country", relations.get(2)
                                         .getDependsOn()
                                         .getRelation(),
                "the first trigger is the one the single-trigger readers see");
        assertEquals(1, relations.get(1)
                                 .getDependsOnTriggers()
                                 .size(),
                "the one-trigger form is a list of one");
    }

    @Test
    void eachTriggerOfADependsOnListIsChecked() {
        assertIssue(SEVERAL_TRIGGERS.replace("{ relation: Region, filterBy: Region }", "{ relation: Country, filterBy: Country }"),
                "dependsOn lists the trigger [Country] twice");
        assertIssue(SEVERAL_TRIGGERS.replace("{ relation: Region, filterBy: Region }", "{ relation: Region, filterBy: district }"),
                "filterBy [district] is not a field or to-one relation of [City]");
        assertIssue(SEVERAL_TRIGGERS.replace("{ relation: Region, filterBy: Region }", "{ relation: Region, filterBy: Region, when: x }"),
                "unknown key [when]");
        assertIssue(SEVERAL_TRIGGERS.replace(
                "{ name: Region, kind: manyToOne, to: Region, dependsOn: { relation: Country, filterBy: Country } }",
                "{ name: Region, kind: manyToOne, to: Region, dependsOn: [] }"), "dependsOn lists no trigger");
        String address = "  - name: Address\n    fields:\n";
        assertIssue(
                SEVERAL_TRIGGERS.replace(address,
                        address + "      - { name: note, type: string, dependsOn: [{ relation: Country, valueFrom: name }] }\n"),
                "field [note] dependsOn takes one trigger");
    }

    private static void assertIssue(String yaml, String expected) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains(expected)),
                "expected [" + expected + "], got: " + ex.getIssues());
    }

    @Test
    void periodLockParsesAndValidates() {
        String yaml = """
                name: ledger
                entities:
                  - name: PeriodStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: AccountingPeriod
                    period: { start: startDate, end: endDate, closedWhen: "Status == CLOSED" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: startDate, type: date }
                      - { name: endDate, type: date }
                    relations:
                      - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus, init: 1 }
                  - name: JournalEntry
                    immutableInPeriod: { period: AccountingPeriod, date: entryDate }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: entryDate, type: date }
                seeds:
                  - name: period-statuses
                    entity: PeriodStatus
                    rows:
                      - { id: 1, name: OPEN }
                      - { id: 2, name: CLOSED }
                """;
        IntentModel model = IntentParser.parse(yaml);
        PeriodIntent period = model.getEntities()
                                   .get(1)
                                   .getPeriod();
        assertEquals("startDate", period.getStart());
        assertEquals("endDate", period.getEnd());
        // The seeded name resolves to the id before the typed mapping, as everywhere a status is named.
        assertEquals("Status == 2", period.getClosedWhen());
        PeriodLockIntent lock = model.getEntities()
                                     .get(2)
                                     .getImmutableInPeriod();
        assertEquals("AccountingPeriod", lock.getPeriod());
        assertEquals("entryDate", lock.getDate());
    }

    @Test
    void periodLockRejectsWhatItCannotGenerate() {
        String timestampBound = """
                name: ledger
                entities:
                  - name: PeriodStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: AccountingPeriod
                    period: { start: startDate, end: endDate, closedWhen: "Status == 2" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: startDate, type: date }
                      - { name: endDate, type: timestamp }
                    relations:
                      - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus, init: 1 }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(timestampBound));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("end [endDate] must be a date field")),
                "expected a bound-type issue, got: " + ex.getIssues());

        String noStatus = """
                name: ledger
                entities:
                  - name: AccountingPeriod
                    period: { start: startDate, end: endDate, closedWhen: "Status == 2" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: startDate, type: date }
                      - { name: endDate, type: date }
                """;
        ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(noStatus));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("closedWhen requires a `function: EntityStatus` relation")),
                "expected a missing-status issue, got: " + ex.getIssues());

        String notARegister = """
                name: ledger
                entities:
                  - name: AccountingPeriod
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: JournalEntry
                    immutableInPeriod: { period: AccountingPeriod, date: entryDate }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: entryDate, type: date }
                """;
        ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(notARegister));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("does not declare period:")),
                "expected a not-a-register issue, got: " + ex.getIssues());

        String unknownRegister = """
                name: ledger
                entities:
                  - name: JournalEntry
                    immutableInPeriod: { period: FiscalPeriod, date: entryDate }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: entryDate, type: date }
                """;
        ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(unknownRegister));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("is not an entity of this model")),
                "expected a cross-model issue, got: " + ex.getIssues());

        String wrongDate = """
                name: ledger
                entities:
                  - name: PeriodStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: AccountingPeriod
                    period: { start: startDate, end: endDate, closedWhen: "Status == 2" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: startDate, type: date }
                      - { name: endDate, type: date }
                    relations:
                      - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus, init: 1 }
                  - name: JournalEntry
                    immutableInPeriod: { period: AccountingPeriod, date: postedAt }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: postedAt, type: timestamp }
                """;
        ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(wrongDate));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("date [postedAt] must be a date field")),
                "expected a date-type issue, got: " + ex.getIssues());
    }

    /**
     * A register of ANOTHER model (#8687): named with {@code model:}, it is resolved at runtime, so the
     * parser accepts a name it cannot see - the owner uses this model and cannot be used back - while
     * the date is still this entity's own.
     */
    @Test
    void immutableInPeriodNamesTheRegisterOfAnotherModel() {
        String yaml = """
                name: cashdesk
                entities:
                  - name: CashOrder
                    immutableInPeriod: { period: FiscalPeriod, model: journal, date: date }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                """;
        IntentModel model = IntentParser.parse(yaml);
        PeriodLockIntent lock = model.getEntities()
                                     .get(0)
                                     .getImmutableInPeriod();
        assertEquals("FiscalPeriod", lock.getPeriod());
        assertEquals("journal", lock.getModel());
        assertEquals("date", lock.getDate());

        String blankModel = yaml.replace("model: journal", "model: \"\"");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(blankModel));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("immutableInPeriod model is blank")),
                "expected a blank-model issue, got: " + ex.getIssues());

        String wrongDate = yaml.replace("{ name: date, type: date }", "{ name: date, type: timestamp }");
        ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(wrongDate));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("date [date] must be a date field")),
                "the own date is still checked, got: " + ex.getIssues());
    }

    @Test
    void immutableWhenParsesAndValidates() {
        String yaml = """
                name: ledger
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: JournalEntry
                    immutableWhen: "Status == 2 || Status == 3"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                """;
        IntentModel model = IntentParser.parse(yaml);
        assertEquals("Status == 2 || Status == 3", model.getEntities()
                                                        .get(1)
                                                        .getImmutableWhen());

        String noStatus = """
                name: ledger
                entities:
                  - name: JournalEntry
                    immutableWhen: "Status == 2"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(noStatus));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("requires a `function: EntityStatus` relation")),
                "expected a missing-status issue, got: " + ex.getIssues());

        String wrongRelation = """
                name: ledger
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: JournalEntry
                    immutableWhen: "State == 2"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                """;
        ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(wrongRelation));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("must reference the EntityStatus relation [Status]")),
                "expected a wrong-relation issue, got: " + ex.getIssues());
    }

    @Test
    void immutableInIsRejectedWithAMigrationMessage() {
        String yaml = """
                name: ledger
                entities:
                  - name: JournalEntry
                    immutableIn: [2]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("renamed") && i.contains("immutableWhen")),
                "expected the immutableIn migration message, got: " + ex.getIssues());
    }

    @Test
    void immutableTrueIsAppendOnlyAndExcludesImmutableWhen() {
        String yaml = """
                name: ledger
                entities:
                  - name: InvoiceSnapshot
                    immutable: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: payload, type: text }
                """;
        assertEquals(Boolean.TRUE, IntentParser.parse(yaml)
                                               .getEntities()
                                               .get(0)
                                               .getImmutable());

        String both = """
                name: ledger
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: JournalEntry
                    immutable: true
                    immutableWhen: "Status == 2"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(both));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("always-immutable subsumes")),
                "expected the mutual-exclusion issue, got: " + ex.getIssues());
    }

    @Test
    void checksParseAndValidate() {
        String yaml = """
                name: ledger
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: JournalEntry
                    checks:
                      - { kind: itemsSumEqual, over: [debit, credit], status: 2, message: "Must balance" }
                      - { kind: itemsMin, count: 1, status: 2, message: "Needs a line" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                  - name: JournalEntryItem
                    checks:
                      - { kind: exactlyOne, fields: [debit, credit], message: "Debit or credit" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                      - { name: credit, type: decimal }
                    relations:
                      - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                """;
        IntentModel model = IntentParser.parse(yaml);
        assertEquals(2, model.getEntities()
                             .get(1)
                             .getChecks()
                             .size());

        // A document check without a status gate would forbid drafting - rejected.
        String noGate = yaml.replace(", status: 2, message: \"Must balance\"", ", message: \"Must balance\"");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(noGate));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("requires a `status` gate")),
                "expected a gate issue, got: " + ex.getIssues());
    }

    /**
     * A {@code compare} check relates two values of the SAME row - the rule that could not be declared
     * at all, so a document was saved and issued with a due date behind its own date (dirigible #7095).
     * Both operands must be own fields of ONE comparison family and the operator is explicit.
     */
    @Test
    void compareChecksParseAndValidate() {
        String yaml = """
                name: billing
                entities:
                  - name: SalesInvoice
                    checks:
                      - { kind: compare, field: due, op: ge, than: date, message: "Due cannot be before the date" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                      - { name: due, type: date }
                      - { name: note, type: string }
                      - { name: total, type: decimal }
                """;
        CheckIntent check = IntentParser.parse(yaml)
                                        .getEntities()
                                        .get(0)
                                        .getChecks()
                                        .get(0);
        assertEquals("due", check.getField());
        assertEquals("ge", check.getOp());
        assertEquals("date", check.getThan());

        assertCompareIssue(yaml.replace("op: ge", "op: after"), "requires `op`");
        assertCompareIssue(yaml.replace("than: date", "than: total"), "must be dates, both timestamps or both numbers");
        assertCompareIssue(yaml.replace("field: due", "field: note"), "only dates, timestamps and numbers compare");
        assertCompareIssue(yaml.replace("than: date", "than: issuedOn"), "is not a field of [SalesInvoice]");
        assertCompareIssue(yaml.replace("field: due", "field: date"), "compares [date] with itself");
        assertCompareIssue(yaml.replace("field: due, op: ge, than: date, ", ""), "exactly one right-hand side");
        // ...and a right-hand side is exactly ONE thing: neither both operands nor none of them.
        assertCompareIssue(yaml.replace("than: date,", "than: date, value: \"CURRENT_DATE\","), "exactly one right-hand side");
    }

    /**
     * A {@code compare} check against a LITERAL (dirigible #7338) - the commonest business validation
     * of all ("a quantity is positive", "a percentage is at most 100"), which had no declaration at all
     * and was hand-edited into the generated {@code validate()} or smuggled into a calculation that
     * throws. The literal is typed by the field it is compared with, and the optional status gate is
     * the routing: with one, the rule holds at the transition rather than on the first draft.
     */
    @Test
    void compareChecksAgainstLiteralsParseAndValidate() {
        String yaml = """
                name: leave
                seeds:
                  - name: request-statuses
                    entity: RequestStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: SUBMITTED }
                entities:
                  - name: RequestStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: VacationRequest
                    checks:
                      - { kind: compare, field: days, op: gt, value: 0, status: SUBMITTED,
                          message: "A request must cover at least one working day" }
                      - { kind: compare, field: share, op: le, value: 100, message: "A share cannot exceed 100%" }
                      - { kind: compare, field: from, op: ge, value: "CURRENT_DATE", message: "Leave cannot start in the past" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: days, type: decimal }
                      - { name: share, type: integer }
                      - { name: from, type: date }
                      - { name: note, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus }
                """;
        List<CheckIntent> checks = IntentParser.parse(yaml)
                                               .getEntities()
                                               .get(1)
                                               .getChecks();
        assertEquals("days", checks.get(0)
                                   .getField());
        assertEquals(0L, checks.get(0)
                               .getValue());
        assertEquals(2, checks.get(0)
                              .getStatus(),
                "the gate resolves the status NAME to its seed id, as every other gate does");
        assertNull(checks.get(1)
                         .getStatus(),
                "a gate is optional - without one the comparison holds on every user write");
        assertEquals("CURRENT_DATE", checks.get(2)
                                           .getValue());

        assertCompareIssue(yaml.replace("value: 100", "value: \"most\""), "is not a number");
        assertCompareIssue(yaml.replace("field: share", "field: note"), "only dates, timestamps and numbers compare");
        assertCompareIssue(yaml.replace("value: \"CURRENT_DATE\"", "value: \"CURRENT_TIMESTAMP\""),
                "compares with dates - use CURRENT_DATE");
        assertCompareIssue(yaml.replace("value: \"CURRENT_DATE\"", "value: \"CURRENT_DATE-PT30M\""), "a date has no time component");
        assertCompareIssue(yaml.replace("value: \"CURRENT_DATE\"", "value: \"next monday\""), "nor a quoted ISO-8601 date");
        assertCompareIssue(yaml.replace("status: SUBMITTED", "status: 2")
                               .replace("function: EntityStatus", "function: Label"),
                "requires the entity to declare a `function: EntityStatus` relation");
    }

    /**
     * An {@code agree} check relates the two records a JUNCTION row links: both must point at the same
     * third thing (dirigible #7409). Nothing in the DSL could say it, so a payment of one customer was
     * allocated against another customer's invoice, in another currency, and the write answered 200 -
     * every module carrying the shape closed it with a hand-written Java guard class instead.
     */
    @Test
    void agreeChecksParseAndValidate() {
        String yaml = """
                name: billing
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Currency
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: code, type: string }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: reference, type: string }
                      - { name: note, type: string }
                      - { name: total, type: decimal }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                      - { name: currency, kind: manyToOne, to: Currency }
                  - name: CustomerPayment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: reference, type: integer }
                      - { name: note, type: string }
                      - { name: total, type: decimal }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                      - { name: currency, kind: manyToOne, to: Currency }
                  - name: InvoicePayment
                    checks:
                      - { kind: agree, relations: [salesInvoice, customerPayment], onProperty: customer,
                          message: "This payment belongs to a different customer than the invoice" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: salesInvoice, kind: manyToOne, to: SalesInvoice }
                      - { name: customerPayment, kind: manyToOne, to: CustomerPayment }
                """;
        CheckIntent check = IntentParser.parse(yaml)
                                        .getEntities()
                                        .get(4)
                                        .getChecks()
                                        .get(0);
        assertEquals(List.of("salesInvoice", "customerPayment"), check.getRelations());
        assertEquals("customer", check.getOnProperty());
        assertNull(check.getWhenNull());

        // A scalar both targets declare agrees too, and so does an explicit whenNull.
        IntentParser.parse(yaml.replace("onProperty: customer", "onProperty: note, whenNull: refuse"));

        assertCompareIssue(yaml.replace("relations: [salesInvoice, customerPayment]", "relations: [salesInvoice]"),
                "requires `relations`: exactly two");
        assertCompareIssue(yaml.replace("relations: [salesInvoice, customerPayment]", "relations: [salesInvoice, salesInvoice]"),
                "twice - a relation always agrees with itself");
        assertCompareIssue(yaml.replace(", onProperty: customer", ""), "requires `onProperty`");
        assertCompareIssue(yaml.replace("onProperty: customer", "on: customer"), "spell it `onProperty`");
        assertCompareIssue(yaml.replace("onProperty: customer", "onProperty: supplier"), "has no field or to-one relation [supplier]");
        // A decimal is not compared for equality by anybody who means it - the line a condition draws.
        assertCompareIssue(yaml.replace("onProperty: customer", "onProperty: total"), "the values an equality is exact on");
        // ...nor may the two sides be different kinds of value: the boxed comparison is always false.
        assertCompareIssue(yaml.replace("onProperty: customer", "onProperty: reference"), "both sides must be the same kind of value");
        assertCompareIssue(yaml.replace("onProperty: customer,", "onProperty: customer, whenNull: maybe,"), "unknown `whenNull`");
        assertCompareIssue(yaml.replace("onProperty: customer,", "onProperty: customer, status: 1,"), "cannot carry a `status` gate");
    }

    /**
     * A side of an {@code agree} may be the record's OWN to-one (#7631): the fiscal year of an opening
     * balance belongs to a company, and so does the balance itself, so what has to agree is
     * {@code Year.Company == Company} - one hop on the left, none on the right. The widening makes one
     * new mistake reachable, comparing two foreign keys of different nomenclatures, which is refused
     * for the reason #7095 refuses it a construct over: the comparison is simply always false.
     */
    @Test
    void anAgreeSideMayBeTheRecordsOwnToOne() {
        String yaml = """
                name: ledger
                entities:
                  - name: Company
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Year
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: company, kind: manyToOne, to: Company }
                  - name: OpeningBalance
                    checks:
                      - { kind: agree, relations: [year, company], onProperty: company,
                          message: "This balance opens the books of another company than its fiscal year" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: year,     kind: manyToOne, to: Year }
                      - { name: company,  kind: manyToOne, to: Company }
                      - { name: customer, kind: manyToOne, to: Customer }
                """;
        CheckIntent check = IntentParser.parse(yaml)
                                        .getEntities()
                                        .get(3)
                                        .getChecks()
                                        .get(0);

        assertEquals(List.of("year", "company"), check.getRelations());
        assertEquals("company", check.getOnProperty());

        // The two keys must be drawn from the same nomenclature - a Company id and a Customer id are
        // never equal, so comparing them is a rule that can only ever refuse.
        assertCompareIssue(yaml.replace("relations: [year, company]", "relations: [year, customer]"),
                "both sides must point at the same entity");
        // And a property neither side can reach still says exactly that, rather than being read as a
        // comparison of the two bare foreign keys.
        assertCompareIssue(yaml.replace("onProperty: company,", "onProperty: supplier,"), "has no field or to-one relation [supplier]");
    }

    /**
     * An {@code exists} check (#8338): a billable line may name a project only when its claim's
     * employee is assigned to it - a row of a third entity, which no other check kind can test for.
     * Each match value is a path on the record, own or one hop; a local target's properties and kinds
     * are checked here, a cross-model target's model must be one {@code uses:} declares.
     */
    @Test
    void existsChecksParseAndValidate() {
        String yaml = """
                name: expenses
                uses:
                  - { model: projects }
                entities:
                  - name: ClaimStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Project
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Assignment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: code, type: string }
                    relations:
                      - { name: project, kind: manyToOne, to: Project }
                      - { name: employee, kind: manyToOne, to: Employee }
                  - name: Claim
                    checks:
                      - { kind: exists, entity: Assignment, match: { employee: employee }, status: SUBMITTED, message: "Not assigned" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: employee, kind: manyToOne, to: Employee }
                      - { name: Status, kind: manyToOne, to: ClaimStatus, function: EntityStatus }
                  - name: ClaimItem
                    checks:
                      - { kind: exists, entity: Assignment, match: { project: project, employee: Claim.employee },
                          when: "billable == true", verbs: [create, update], message: "Not assigned to the project" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: billable, type: boolean }
                    relations:
                      - { name: Claim, kind: manyToOne, to: Claim, composition: true }
                      - { name: project, kind: manyToOne, to: Project }
                seeds:
                  - name: claim-statuses
                    entity: ClaimStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: SUBMITTED }
                """;
        IntentModel model = IntentParser.parse(yaml);
        CheckIntent line = model.getEntities()
                                .get(5)
                                .getChecks()
                                .get(0);
        assertEquals("Assignment", line.getEntity());
        assertEquals(Map.of("project", "project", "employee", "Claim.employee"), line.getMatch());
        assertEquals(2, model.getEntities()
                             .get(4)
                             .getChecks()
                             .get(0)
                             .getStatus(),
                "the gate resolves to its seed id like every other check's");

        // A cross-model target is the uses: owner's - its properties are read from that .model at
        // generation.
        IntentParser.parse(yaml.replace("entity: Assignment, match: { project", "entity: Assignment, model: projects, match: { project"));
        assertCompareIssue(yaml.replace("entity: Assignment, match: { project", "entity: Assignment, model: hr, match: { project"),
                "references undeclared model [hr] - add it to uses:");
        assertCompareIssue(yaml.replace("entity: Assignment, match: { project", "entity: Assignee, match: { project"),
                "entity [Assignee] is not a declared entity");
        assertCompareIssue(yaml.replace("entity: Assignment, match: { project", "entity: ClaimItem, match: { project"),
                "reads its own entity [ClaimItem]");
        assertCompareIssue(yaml.replace("match: { project: project, employee: Claim.employee },", ""), "requires `match`");
        assertCompareIssue(yaml.replace("project: project, employee", "project: projct, employee"),
                "has no field or to-one relation [projct]");
        assertCompareIssue(yaml.replace("project: project, employee", "projct: project, employee"),
                "match [projct] is not a field or to-one relation of [Assignment]");
        assertCompareIssue(yaml.replace("project: project, employee", "code: project, employee"),
                "both sides must be the same kind of value");
        assertCompareIssue(yaml.replace("when: \"billable == true\"", "when: \"billed == true\""),
                "has no field or to-one relation [billed]");
        assertCompareIssue(yaml.replace("when: \"billable == true\"", "when: []"), "when must not be an empty list");
        assertCompareIssue(yaml.replace("verbs: [create, update]", "verbs: [create, update, delete]"), "names delete in `verbs`");
        assertCompareIssue(yaml.replace(", message: \"Not assigned to the project\"", ""), "requires `message`");
        assertCompareIssue(yaml.replace("verbs: [create, update],", "status: 2,"), "declares no `function: EntityStatus` relation");
        assertCompareIssue(yaml.replace("verbs: [create, update],", "severity: warn,"), "cannot carry `severity: warn`");
    }

    /**
     * {@code checks: notExists} (#8002, #8623): a move into the gated status refused while a row of
     * another entity matches - a period closed with a draft entry dated inside it, here - with the
     * target's status names resolved against the TARGET's nomenclature and a model this one does not
     * use accepted as a target counted by name.
     */
    @Test
    void notExistsChecksParseAndValidate() {
        String yaml = """
                name: journal
                uses:
                  - { model: partners }
                entities:
                  - name: PeriodStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: FiscalPeriod
                    checks:
                      - kind: notExists
                        entity: JournalEntry
                        where: ["Status in [DRAFT, HELD]", "date >= fromDate", "date <= toDate"]
                        status: CLOSED
                        message: "{count} draft entries are dated in this period"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: fromDate, type: date }
                      - { name: toDate, type: date }
                    relations:
                      - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus }
                  - name: JournalEntry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                      - { name: memo, type: string }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus }
                      - { name: period, kind: manyToOne, to: FiscalPeriod }
                seeds:
                  - name: period-statuses
                    entity: PeriodStatus
                    rows:
                      - { id: 1, name: OPEN }
                      - { id: 2, name: CLOSED }
                  - name: entry-statuses
                    entity: EntryStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: POSTED }
                      - { id: 3, name: HELD }
                """;
        IntentModel model = IntentParser.parse(yaml);
        CheckIntent check = model.getEntities()
                                 .get(2)
                                 .getChecks()
                                 .get(0);
        assertEquals(2, check.getStatus(), "the gate is the period's own CLOSED");
        assertEquals(List.of("Status in [1, 3]", "date >= fromDate", "date <= toDate"), check.getWhere(),
                "the status names resolve against the ENTRY's nomenclature");

        // match: alone, a literal compare, a null test, and a model this one does not use (#8623).
        IntentParser.parse(
                yaml.replace("where: [\"Status in [DRAFT, HELD]\", \"date >= fromDate\", \"date <= toDate\"]", "match: { period: id }"));
        IntentParser.parse(yaml.replace("\"date <= toDate\"", "\"amount > 0\", \"memo == null\""));
        IntentParser.parse(yaml.replace("entity: JournalEntry", "entity: Quotation\n        model: quotations")
                               .replace("[\"Status in [DRAFT, HELD]\", ", "[\"Status in [3, 4]\", "));

        assertCompareIssue(yaml.replace("status: CLOSED", ""), "requires a `status` gate");
        assertCompareIssue(yaml.replace("where: [\"Status in [DRAFT, HELD]\", \"date >= fromDate\", \"date <= toDate\"]", ""),
                "requires `match` and/or `where`");
        assertCompareIssue(yaml.replace("\"date <= toDate\"", "\"dat <= toDate\""),
                "names [dat], which is not a field or to-one relation of [JournalEntry]");
        assertCompareIssue(yaml.replace("\"date <= toDate\"", "\"memo <= toDate\""), "orders [memo], which is not a date");
        assertCompareIssue(yaml.replace("\"date <= toDate\"", "\"date <= name\""), "both sides must be the same kind of value");
        assertCompareIssue(yaml.replace("\"date <= toDate\"", "\"date <= toDat\""), "has no field or to-one relation [toDat]");
        assertCompareIssue(yaml.replace("\"date <= toDate\"", "\"date <= '2026-01-01'\""), "orders a [date] against a literal");
        assertCompareIssue(yaml.replace("\"date <= toDate\"", "\"date ~ toDate\""), "is not `<property of the target> <op>");
        assertCompareIssue(yaml.replace("\"date <= toDate\"", "\"amount == 'x'\""), "which is not a value of that type");
        assertCompareIssue(yaml.replace("DRAFT, HELD", "DRAFT, LOST"), "names [LOST], which is not a seeded status of [EntryStatus]");
        assertCompareIssue(yaml.replace("status: CLOSED", "status: CLOSED\n        verbs: [create, update]"), "carries `verbs`");
        assertCompareIssue(yaml.replace("entity: JournalEntry", "entity: FiscalPeriod")
                               .replace("where: [\"Status in [DRAFT, HELD]\", \"date >= fromDate\", \"date <= toDate\"]",
                                       "match: { name: name }"),
                "reads its own entity [FiscalPeriod]");

        // having: (#9106) - an aggregate of the matching rows, count(*) or the sum of a number field.
        String having = yaml.replace("status: CLOSED", "having: [\"sum(amount) != 0\", \"count(*) > 1\"]\n        status: CLOSED");
        assertEquals(List.of("sum(amount) != 0", "count(*) > 1"), IntentParser.parse(having)
                                                                              .getEntities()
                                                                              .get(2)
                                                                              .getChecks()
                                                                              .get(0)
                                                                              .getHaving());
        IntentParser.parse(having.replace("entity: JournalEntry", "entity: Quotation\n        model: quotations")
                                 .replace("[\"Status in [DRAFT, HELD]\", ", "[\"Status in [3, 4]\", "));
        assertCompareIssue(having.replace("sum(amount)", "sum(amout)"), "sums [amout], which is not a field of [JournalEntry]");
        assertCompareIssue(having.replace("sum(amount)", "sum(memo)"), "sums [memo], a [string] - only a number field is summed");
        assertCompareIssue(having.replace("sum(amount)", "sum(Status)"), "sums [Status], which is not a field of [JournalEntry]");
        assertCompareIssue(having.replace("sum(amount)", "avg(amount)"), "aggregates with [avg]");
        assertCompareIssue(having.replace("count(*)", "count(amount)"), "aggregates with [count]");
        assertCompareIssue(having.replace("!= 0", "!= 'x'"), "is not `<aggregate>(<property of the target> or *) <op> <number>`");
        assertCompareIssue(having.replace("[\"sum(amount) != 0\", \"count(*) > 1\"]", "[]"), "having must not be an empty list");
        assertCompareIssue(having.replace("kind: notExists", "kind: requiredWhen"), "carries `having`");
    }

    /**
     * The soft tier (#7466): the three cases the billing review asked for - a second customer with the
     * same name, a second product with the same name, a document line at price zero - are warnings the
     * person saving confirms, never refusals. A warning lives where a person writes, so only the
     * ungated row-level kinds take {@code severity: warn}, and the two warning-only kinds refuse
     * {@code severity: error}.
     */
    @Test
    void warningChecksParseAndValidate() {
        String yaml = """
                name: billing
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Customer
                    checks:
                      - { kind: duplicate, fields: [name], message: "A customer with this name already exists" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: discount, type: decimal }
                  - name: SalesInvoice
                    checks:
                      - { kind: itemsCompare, field: price, op: gt, value: 0, message: "{count} line(s) at price zero" }
                      - { kind: compare, field: total, op: le, value: 100000, severity: warn, message: "An unusually large invoice" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                      - { name: customer, kind: manyToOne, to: Customer }
                  - name: SalesInvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: price, type: decimal }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                """;
        IntentModel model = IntentParser.parse(yaml);
        CheckIntent duplicate = model.getEntities()
                                     .get(1)
                                     .getChecks()
                                     .get(0);
        assertTrue(duplicate.isWarning(), "a duplicate is a warning without saying so");
        List<CheckIntent> invoiceChecks = model.getEntities()
                                               .get(2)
                                               .getChecks();
        assertTrue(invoiceChecks.get(0)
                                .isWarning());
        assertEquals("warn", invoiceChecks.get(1)
                                          .getSeverity());
        assertTrue(invoiceChecks.get(1)
                                .isWarning());

        // A relation repeats too (compared by its key).
        IntentParser.parse(yaml.replace("fields: [name], message", "fields: [name, discount], message"));

        assertCompareIssue(yaml.replace("fields: [name], message", "fields: [nickname], message"),
                "field [nickname] is not a field or to-one relation of [Customer]");
        assertCompareIssue(yaml.replace("fields: [name], message", "message"), "requires `fields`");
        assertCompareIssue(yaml.replace("fields: [name], message", "fields: [name], severity: error, message"),
                "a hard refusal of a second record with the same values is `unique:`");
        assertCompareIssue(yaml.replace("severity: warn", "severity: soft"), "unknown `severity` [soft]");
        // A gated check fires inside a transition, where nobody can answer the question.
        assertCompareIssue(yaml.replace("severity: warn,", "severity: warn, status: 2,"), "there is nobody to confirm a warning");
        assertCompareIssue(yaml.replace("field: price, op: gt, value: 0", "field: price, op: gt, value: 0, status: 2"),
                "cannot carry a `status` gate");
        // itemsCompare is a literal compare read off the ITEMS entity, validated as one.
        assertCompareIssue(yaml.replace("field: price, op: gt", "field: cost, op: gt"),
                "field [cost] is not a field of [SalesInvoiceItem]");
        assertCompareIssue(yaml.replace("field: price, op: gt, value: 0", "field: price, op: gt, than: price"), "not `than`");
        assertCompareIssue(yaml.replace("field: price, op: gt, value: 0", "field: price, op: gt"), "requires `value`");
        assertCompareIssue(yaml.replace("field: price, op: gt, value: 0,", "field: price, op: gt, value: 0, severity: error,"),
                "a hard per-line rule is a `compare` check on the items entity");
        assertCompareIssue(yaml.replace("- { kind: duplicate, fields: [name]", "- { kind: itemsCompare, field: name, op: gt, value: 0"),
                "requires the entity to own a composition child");
    }

    /**
     * #9195: {@code except:} lists the values of a {@code duplicate}'s one text field that repeat
     * nothing - a placeholder many records share. It is quoted text on a single-field check, on the
     * warning and on the gated twin alike; {@code when:} is not a key of a duplicate and is refused by
     * name rather than read by nothing, and no other kind takes {@code except}.
     */
    @Test
    void aDuplicateLeavesOutItsExceptedValues() {
        String yaml = """
                name: partners
                entities:
                  - name: CustomerStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Customer
                    checks:
                      - { kind: duplicate, fields: [vatNumber], except: ['999999999999999', 'n/a'], message: "Already there: {match}" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: vatNumber, type: string }
                      - { name: discount, type: decimal }
                    relations:
                      - { name: Status, kind: manyToOne, to: CustomerStatus, function: EntityStatus, init: 1 }
                seeds:
                  - name: customer-statuses
                    entity: CustomerStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: ACTIVE }
                """;
        CheckIntent check = IntentParser.parse(yaml)
                                        .getEntities()
                                        .get(1)
                                        .getChecks()
                                        .get(0);
        assertEquals(List.of("999999999999999", "n/a"), check.getExcept());
        assertTrue(check.isWarning());

        // The gated twin leaves the same values out.
        IntentParser.parse(
                yaml.replace("except: ['999999999999999', 'n/a']", "except: ['999999999999999'], status: ACTIVE, among: [ACTIVE]"));

        assertCompareIssue(yaml.replace("except: ['999999999999999', 'n/a']", "when: \"vatNumber != '999999999999999'\""),
                "carries `when` - a duplicate check takes no condition");
        assertCompareIssue(yaml.replace("fields: [vatNumber]", "fields: [vatNumber, name]"), "carries `except` over 2 fields");
        assertCompareIssue(yaml.replace("fields: [vatNumber]", "fields: [discount]"), "carries `except` on [discount], a [decimal]");
        assertCompareIssue(yaml.replace("fields: [vatNumber]", "fields: [Status]"), "carries `except` on the relation [Status]");
        assertCompareIssue(yaml.replace("except: ['999999999999999', 'n/a']", "except: []"), "has an empty `except`");
        assertCompareIssue(yaml.replace("except: ['999999999999999', 'n/a']", "except: [999999999999999]"), "is not text - quote it");
        assertCompareIssue(yaml.replace("except: ['999999999999999', 'n/a']", "except: ['  ']"), "has a blank entry in `except`");
        assertCompareIssue(
                yaml.replace("{ kind: duplicate, fields: [vatNumber], except", "{ kind: exactlyOne, fields: [vatNumber, name], except"),
                "only a duplicate check leaves values out of its comparison");
    }

    /**
     * #7750: a {@code duplicate} with a {@code status} gate is the refusing twin of the warning - the
     * move into the gate is refused while another row with the same values holds one of {@code among}.
     * The statuses resolve by name, {@code among} is required with the gate and refused without it, and
     * a warning cannot be gated.
     */
    @Test
    void gatedDuplicateChecksParseAndValidate() {
        String yaml = """
                name: purchases
                entities:
                  - name: BillStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Supplier
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Bill
                    checks:
                      - { kind: duplicate, fields: [Supplier, supplierNumber], message: "Already entered: {match}" }
                      - { kind: duplicate, fields: [Supplier, supplierNumber], status: APPROVED, among: [APPROVED, PAID],
                          severity: error, message: "Already approved: {match}" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: supplierNumber, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: BillStatus, function: EntityStatus, init: 1 }
                      - { name: Supplier, kind: manyToOne, to: Supplier }
                seeds:
                  - name: bill-statuses
                    entity: BillStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: APPROVED }
                      - { id: 3, name: PAID }
                      - { id: 4, name: CANCELLED }
                """;
        IntentModel model = IntentParser.parse(yaml);
        List<CheckIntent> checks = model.getEntities()
                                        .get(2)
                                        .getChecks();
        assertTrue(checks.get(0)
                         .isWarning(),
                "an ungated duplicate stays a warning");
        CheckIntent gated = checks.get(1);
        assertFalse(gated.isWarning(), "a gated duplicate refuses");
        assertEquals(2, gated.getStatus());
        assertEquals(List.of(2, 3), gated.getAmong());

        // severity is optional on the gated one - it refuses either way.
        IntentParser.parse(yaml.replace("severity: error, message: \"Already approved", "message: \"Already approved"));

        assertCompareIssue(yaml.replace(", among: [APPROVED, PAID]", ""), "with a `status` gate requires `among`");
        assertCompareIssue(yaml.replace("among: [APPROVED, PAID]", "among: [APPROVED, ARCHIVED]"), "ARCHIVED");
        assertCompareIssue(yaml.replace("severity: error, message: \"Already approved", "severity: warn, message: \"Already approved"),
                "there is nobody to confirm a warning");
        assertCompareIssue(
                yaml.replace("supplierNumber], message: \"Already entered", "supplierNumber], among: [PAID], message: \"Already entered"),
                "carries `among` without a `status` gate");
        assertCompareIssue(yaml.replace("{ kind: duplicate, fields: [Supplier, supplierNumber], message",
                "{ kind: compare, field: supplierNumber, op: ne, value: x, among: [PAID], message"), "only a duplicate check");
        // The ungated hard refusal still points at unique: - and now at the gate too.
        assertCompareIssue(
                yaml.replace("supplierNumber], message: \"Already entered", "supplierNumber], severity: error, message: \"Already entered"),
                "a duplicate with a `status` gate and `among`");
        // The gate is read off the record's own status.
        assertCompareIssue(yaml.replace("function: EntityStatus, ", "")
                               .replace("status: APPROVED, among: [APPROVED, PAID]", "status: 2, among: [2, 3]"),
                "requires a `function: EntityStatus` relation");
    }

    /**
     * #7611: a check's {@code message} is ONE text in the module's default language - a per-language
     * map is refused, pointing at the catalogs - and an optional {@code id} names it in them.
     */
    @Test
    void checkMessagesAreOneTextAndMayCarryAnId() {
        String yaml = """
                name: billing
                languages: [en, bg]
                entities:
                  - name: Customer
                    checks:
                      - id: discountCap
                        kind: compare
                        field: discount
                        op: le
                        value: 50
                        message: "The discount is at most 50%"
                      - { kind: compare, field: credit, op: ge, value: 0, message: "The credit is never negative" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: discount, type: decimal }
                      - { name: credit, type: decimal }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - name: customer
                        kind: manyToOne
                        to: Customer
                        pickable: { when: "discount != null", message: "No discount agreed" }
                """;
        IntentModel model = IntentParser.parse(yaml);
        CheckIntent cap = model.getEntities()
                               .get(0)
                               .getChecks()
                               .get(0);
        assertEquals("The discount is at most 50%", cap.getMessage());
        assertEquals("discountCap", cap.getId());
        CheckIntent plain = model.getEntities()
                                 .get(0)
                                 .getChecks()
                                 .get(1);
        assertEquals("The credit is never negative", plain.getMessage());
        assertNull(plain.getId());

        // A per-language map is refused - translations live in the module's catalogs, like a label's.
        assertCompareIssue(
                yaml.replace("message: \"The discount is at most 50%\"",
                        "message: { en: \"The discount is at most 50%\", bg: \"Отстъпката е най-много 50%\" }"),
                "check [compare] message is a map - a message is one text in the module's default language");
        assertCompareIssue(yaml.replace("message: \"No discount agreed\"", "message: { en: \"No discount agreed\", bg: \"Без отстъпка\" }"),
                "relation [customer] pickable message is a map");
        assertCompareIssue(yaml.replace("id: discountCap", "id: 1cap"), "must be an identifier");
        assertCompareIssue(yaml.replace("- { kind: compare, field: credit", "- { id: discountCap, kind: compare, field: credit"),
                "is declared by another check of the same entity");
    }

    @Test
    void severityWarnIsRefusedOnTheKindsNobodyIsAskedAbout() {
        String yaml = """
                name: ledger
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: JournalEntry
                    checks:
                      - { kind: itemsMin, count: 1, status: 2, severity: warn, message: "Needs a line" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                """;
        assertCompareIssue(yaml, "cannot carry `severity: warn`");
    }

    /**
     * A {@code compare} whose {@code than} reads ANOTHER record (#8494): a formula over the fields of
     * one to-one relation, checked at the move into its gate status - the protocol's stored base
     * against what its purchase invoice says when it is issued.
     */
    @Test
    void compareChecksAgainstARelatedRecordParseAndValidate() {
        String yaml = """
                name: vat
                seeds:
                  - name: protocol-statuses
                    entity: ProtocolStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: ISSUED }
                entities:
                  - name: ProtocolStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: PurchaseInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: net, type: decimal }
                      - { name: credited, type: decimal }
                      - { name: note, type: string }
                  - name: VatProtocol
                    checks:
                      - { kind: compare, field: base, op: eq, than: "PurchaseInvoice.net - PurchaseInvoice.credited", status: ISSUED,
                          message: "The purchase invoice changed since this protocol was drafted" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: base, type: decimal }
                      - { name: issuedOn, type: date }
                    relations:
                      - { name: PurchaseInvoice, kind: manyToOne, to: PurchaseInvoice }
                      - { name: Status, kind: manyToOne, to: ProtocolStatus, function: EntityStatus }
                """;
        CheckIntent check = IntentParser.parse(yaml)
                                        .getEntities()
                                        .get(2)
                                        .getChecks()
                                        .get(0);
        assertEquals("PurchaseInvoice.net - PurchaseInvoice.credited", check.getThan());
        assertEquals(2, check.getStatus());
        IntentParser.parse(yaml.replace("PurchaseInvoice.net - PurchaseInvoice.credited", "round(PurchaseInvoice.net * 0.2, 2)"));
        IntentParser.parse(
                yaml.replace("PurchaseInvoice.net - PurchaseInvoice.credited", "min(PurchaseInvoice.net, PurchaseInvoice.credited, 100)"));

        assertCompareIssue(yaml.replace(" status: ISSUED,", ""), "reads another record - declare the `status` it is checked at");
        assertCompareIssue(yaml.replace("field: base", "field: issuedOn"), "a formula over another record compares with a number");
        assertCompareIssue(yaml.replace("PurchaseInvoice.credited", "PurchaseInvoice.note"),
                "[PurchaseInvoice.Note] is a [string] - a formula reads numbers");
        assertCompareIssue(yaml.replace("PurchaseInvoice.credited", "PurchaseInvoice.missing"),
                "[PurchaseInvoice] has no field or to-one relation [missing]");
        assertCompareIssue(yaml.replace("PurchaseInvoice.credited", "Status.id"), "every term reads the same to-one relation");
        assertCompareIssue(yaml.replace("PurchaseInvoice.credited", "base"), "every term is a <relation>.<field>");
        assertCompareIssue(yaml.replace("PurchaseInvoice.net - ", "sqrt(PurchaseInvoice.net) - "), "calls [sqrt]");
        assertCompareIssue(yaml.replace("PurchaseInvoice.net - ", "abs(PurchaseInvoice.net, 2) - "), "[abs] takes 1 argument, not 2");
        assertCompareIssue(yaml.replace(" - PurchaseInvoice.credited", " % 2"), "has [%]");
    }

    private static void assertCompareIssue(String yaml, String expected) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains(expected)),
                "expected an issue containing [" + expected + "], got: " + ex.getIssues());
    }

    @Test
    void conditionallyRequiredValuesParseAndValidate() {
        String yaml = """
                name: sales
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 4, name: SENT }
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: email, type: string }
                  - name: SalesInvoice
                    checks:
                      - { kind: requiredWhen, field: Customer.email, when: "sentMethod == 1", status: SENT,
                          message: "Sent Method is E-mail but the customer has no e-mail address" }
                      - { kind: requiredWhen, field: reference, when: ["sentMethod == 1", "kind == 'export'"],
                          message: "An e-mailed export needs a reference" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: sentMethod, type: integer }
                      - { name: kind, type: string }
                      - { name: reference, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: DRAFT }
                      - { name: Customer, kind: manyToOne, to: Customer, required: true }
                """;
        IntentModel model = IntentParser.parse(yaml);
        org.eclipse.dirigible.components.intent.model.EntityIntent invoice = model.getEntities()
                                                                                  .get(2);
        assertEquals(2, invoice.getChecks()
                               .size());
        // The gate resolves the seeded status NAME to its id, like every other status site.
        assertEquals(4, invoice.getChecks()
                               .get(0)
                               .getStatus());

        // The value must resolve - a path walking on past the relation names nothing readable.
        String unknown = yaml.replace("field: Customer.email", "field: Customer.mail");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(unknown));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("has no field or to-one relation [mail]")),
                "expected an unresolved value issue, got: " + ex.getIssues());

        // A condition the generator cannot compile would leave the value unconditionally required.
        String malformed = yaml.replace("when: \"sentMethod == 1\"", "when: \"sentMethod is email\"");
        IntentValidationException garbled = assertThrows(IntentValidationException.class, () -> IntentParser.parse(malformed));
        assertTrue(garbled.getIssues()
                          .stream()
                          .anyMatch(i -> i.contains("must be `<Property> ==|!= <literal>`")),
                "expected a condition-shape issue, got: " + garbled.getIssues());

        // A comparison across types never holds, so it is refused rather than silently switched off.
        String mistyped = yaml.replace("when: \"sentMethod == 1\"", "when: \"sentMethod == 'email'\"");
        IntentValidationException wrongType = assertThrows(IntentValidationException.class, () -> IntentParser.parse(mistyped));
        assertTrue(wrongType.getIssues()
                            .stream()
                            .anyMatch(i -> i.contains("which is not a value of that type")),
                "expected a literal-type issue, got: " + wrongType.getIssues());

        // The condition is read off the record itself - nothing is loaded to evaluate it.
        String foreign = yaml.replace("when: \"sentMethod == 1\"", "when: \"postage == 1\"");
        IntentValidationException unknownProperty = assertThrows(IntentValidationException.class, () -> IntentParser.parse(foreign));
        assertTrue(unknownProperty.getIssues()
                                  .stream()
                                  .anyMatch(i -> i.contains("is not a field or to-one relation of [SalesInvoice]")),
                "expected an unknown-property issue, got: " + unknownProperty.getIssues());

        // A field declared without a `type:` is a string here as it is everywhere else in the DSL -
        // the guard is legal, and the type must not reach the immutable set's contains() as a null,
        // which throws and answered a 500 for a legal intent (#7237).
        String typeless = yaml.replace("- { name: kind, type: string }", "- { name: kind }");
        assertEquals(2, IntentParser.parse(typeless)
                                    .getEntities()
                                    .get(2)
                                    .getChecks()
                                    .size());

        // A type is matched case-insensitively: `Integer` is the declaration the rest of the parser
        // lower-cases, so a guard on it is not "a [Integer] field" the condition cannot compare.
        String spelled = yaml.replace("- { name: sentMethod, type: integer }", "- { name: sentMethod, type: Integer }");
        assertEquals(2, IntentParser.parse(spelled)
                                    .getEntities()
                                    .get(2)
                                    .getChecks()
                                    .size());

        // A type without an exact equality is still refused, and named as authored.
        String inexact = yaml.replace("- { name: sentMethod, type: integer }", "- { name: sentMethod, type: decimal }");
        IntentValidationException notGuardable = assertThrows(IntentValidationException.class, () -> IntentParser.parse(inexact));
        assertTrue(notGuardable.getIssues()
                               .stream()
                               .anyMatch(i -> i.contains("which is a [decimal] field")),
                "expected a guardable-type issue, got: " + notGuardable.getIssues());
    }

    @Test
    void conditionalRefusalsParseAndValidate() {
        String yaml = """
                name: sales
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 7, name: PAID }
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: DRAFT }
                  - name: SalesInvoiceCustomerPayment
                    checks:
                      - { kind: forbidWhen, when: "SalesInvoice.Status == PAID",
                          message: "Cannot add a payment to a fully paid invoice" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, required: true, composition: true }
                """;
        IntentModel model = IntentParser.parse(yaml);
        org.eclipse.dirigible.components.intent.model.CheckIntent check = model.getEntities()
                                                                               .get(2)
                                                                               .getChecks()
                                                                               .get(0);
        assertEquals("forbidWhen", check.getKind());
        // The status NAME one hop away resolves against the RELATION TARGET's nomenclature (PAID -> 7).
        assertEquals("SalesInvoice.Status == 7", String.valueOf(check.getWhen()));

        // A forbidWhen carries the condition alone - no value to read.
        String withField = yaml.replace("when: \"SalesInvoice.Status == PAID\",", "field: amount, when: \"SalesInvoice.Status == PAID\",");
        assertForbidIssue(withField, "carries a `field`");

        // The message is the whole point - it is what the user is told when the write is refused.
        String noMessage = yaml.replace("""
                message: "Cannot add a payment to a fully paid invoice" }""", "}");
        assertForbidIssue(noMessage, "requires `message`");

        // A misspelt status is a generation error, never a silently-never-matching guard.
        assertForbidIssue(yaml.replace("== PAID", "== PAYED"), "not a seeded status");

        // The one-hop relation must exist - the walker refuses a path that names nothing readable.
        assertForbidIssue(yaml.replace("SalesInvoice.Status ==", "Invoice.Status =="), "has no to-one relation [Invoice]");

        // A requiredWhen walks a dotted term the same way (#7495), so a hop naming nothing readable is
        // refused by the walker - not waved through, and not read as a record-local property.
        String requiredDotted = yaml.replace("kind: forbidWhen, when: \"SalesInvoice.Status == PAID\",",
                "kind: requiredWhen, field: amount, when: \"SalesInvoice.Amount == 5\",");
        assertForbidIssue(requiredDotted, "[SalesInvoice] has no field or to-one relation [Amount]");

        // A verb scope (#7710): "no new allocation onto a PAID invoice" leaves the delete alone.
        String scoped =
                yaml.replace("when: \"SalesInvoice.Status == PAID\",", "when: \"SalesInvoice.Status == PAID\", verbs: [create, update],");
        assertEquals(List.of("create", "update"), IntentParser.parse(scoped)
                                                              .getEntities()
                                                              .get(2)
                                                              .getChecks()
                                                              .get(0)
                                                              .getVerbs());
        IntentParser.parse(scoped.replace("verbs: [create, update]", "verbs: [delete]"));
        // Refused, each because it would not mean what it says: a rule covering nothing, a verb that does
        // not exist, half of the create/update pair the generated checks read as one, a scope on a kind
        // that never reaches the delete, and the YAML-unsafe `on` spelling the issue first proposed.
        assertForbidIssue(scoped.replace("verbs: [create, update]", "verbs: []"), "has an empty `verbs`");
        assertForbidIssue(scoped.replace("verbs: [create, update]", "verbs: [create, remove]"), "unknown verb [remove]");
        assertForbidIssue(scoped.replace("verbs: [create, update]", "verbs: [create, delete]"), "names only one of create and update");
        assertForbidIssue(scoped.replace("verbs: [create, update]", "verbs: [create, update], severity: warn"),
                "carries both `severity: warn` and `verbs`");
        assertForbidIssue(requiredDotted.replace("when: \"SalesInvoice.Amount == 5\",", "when: \"amount == 5\", verbs: [delete],"),
                "carries `verbs` - only a forbidWhen is scoped by verb");
        assertForbidIssue(scoped.replace("verbs: [create, update]", "on: [create, update]"),
                "a forbidWhen's verb scope is spelled `verbs`");
    }

    @Test
    void requiredWhenConditionMayReadAToOneHop() {
        // Issue #7495: which of the customer's identifiers an invoice needs at issue depends on the
        // CUSTOMER's kind - the condition reads the referenced row, as the value already could.
        String yaml = """
                name: sales
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 3, name: ISSUED }
                  - name: customer-statuses
                    entity: CustomerStatus
                    rows:
                      - { id: 1, name: PROSPECT }
                      - { id: 2, name: ACTIVE }
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: CustomerStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: CustomerKind
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: registrationNumber, type: string }
                      - { name: vatNumber, type: string }
                      - { name: vatRegistered, type: boolean }
                    relations:
                      - { name: Kind, kind: manyToOne, to: CustomerKind }
                      - { name: Status, kind: manyToOne, to: CustomerStatus, function: EntityStatus, init: PROSPECT }
                  - name: SalesInvoice
                    checks:
                      - { kind: requiredWhen, field: Customer.registrationNumber, when: "Customer.Kind == 1", status: ISSUED,
                          message: "A business customer needs a registration number" }
                      - { kind: requiredWhen, field: Customer.vatNumber,
                          when: ["Customer.Kind == 1", "Customer.vatRegistered == true", "Customer.Status == ACTIVE"],
                          status: ISSUED, message: "A VAT-registered business customer needs a VAT number" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: DRAFT }
                      - { name: Customer, kind: manyToOne, to: Customer, required: true }
                """;
        IntentModel model = IntentParser.parse(yaml);
        java.util.List<org.eclipse.dirigible.components.intent.model.CheckIntent> checks = model.getEntities()
                                                                                                .get(4)
                                                                                                .getChecks();
        assertEquals("Customer.Kind == 1", String.valueOf(checks.get(0)
                                                                .getWhen()));
        // A status NAME one hop away resolves against the CUSTOMER's nomenclature (ACTIVE -> 2), never
        // against the invoice's own - where ACTIVE is no status at all, and a same-named one would be a
        // different id.
        assertEquals("[Customer.Kind == 1, Customer.vatRegistered == true, Customer.Status == 2]", String.valueOf(checks.get(1)
                                                                                                                        .getWhen()));

        // The hop's terminal must exist on the target.
        assertForbidIssue(yaml.replace("when: \"Customer.Kind == 1\"", "when: \"Customer.Sort == 1\""),
                "[Customer] has no field or to-one relation [Sort]");
        // A to-one is compared by its integer key: a word there is not a value of it.
        assertForbidIssue(yaml.replace("when: \"Customer.Kind == 1\"", "when: \"Customer.Kind == business\""),
                "a [integer], with [business], which is not a value of that type");
        // A mistyped literal against a hop field never holds, so it is refused like a record-local one.
        assertForbidIssue(yaml.replace("\"Customer.vatRegistered == true\"", "\"Customer.vatRegistered == 'yes'\""),
                "a [boolean], with ['yes'], which is not a value of that type");
        // A misspelt status name one hop away is a validation error, never a silently-never-matching guard.
        assertForbidIssue(yaml.replace("== ACTIVE", "== ACTIV"), "not a seeded status");
    }

    private static void assertForbidIssue(String yaml, String expected) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains(expected)),
                "expected an issue containing [" + expected + "], got: " + ex.getIssues());
    }

    @Test
    void hierarchyAndLeafOnlyParse() {
        String yaml = """
                name: ledger
                entities:
                  - name: Account
                    hierarchy: Parent
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, required: true, length: 10 }
                    relations:
                      - { name: Parent, kind: manyToOne, to: Account }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                    relations:
                      - { name: Account, kind: manyToOne, to: Account, required: true, leafOnly: true }
                """;
        IntentModel model = IntentParser.parse(yaml);
        assertEquals("Parent", model.getEntities()
                                    .get(0)
                                    .getHierarchy());
        assertTrue(model.getEntities()
                        .get(1)
                        .getRelations()
                        .get(0)
                        .isLeafOnly());
    }

    @Test
    void hierarchyMustNameAnOptionalSelfRelation() {
        String yaml = """
                name: ledger
                entities:
                  - name: Category
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Account
                    hierarchy: Category
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Category, kind: manyToOne, to: Category }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("must target the entity itself")),
                "expected a self-relation issue, got: " + ex.getIssues());
    }

    @Test
    void treeIsAcceptedOnAnOptionalSelfReference() {
        String yaml = """
                name: projects
                entities:
                  - name: ProjectTask
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Parent, kind: manyToOne, to: ProjectTask, tree: true, treeMessage: "A task cannot sit under itself" }
                """;
        RelationIntent parent = IntentParser.parse(yaml)
                                            .getEntities()
                                            .get(0)
                                            .getRelations()
                                            .get(0);
        assertTrue(parent.isTree());
        assertEquals("A task cannot sit under itself", parent.getTreeMessage());
    }

    @Test
    void treeIsRefusedOnAnythingButAnOptionalManyToOneSelfReference() {
        String yaml = """
                name: projects
                entities:
                  - name: Project
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: ProjectTask
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Project, kind: manyToOne, to: Project, tree: true }
                      - { name: Parent, kind: manyToOne, to: ProjectTask, required: true, tree: true }
                      - { name: Previous, kind: manyToOne, to: ProjectTask, treeMessage: "no tree" }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        List<String> issues = ex.getIssues();
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("relation [Project] declares `tree: true` but points to [Project]")),
                issues.toString());
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("relation [Parent] declares `tree: true` but is required")),
                issues.toString());
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("relation [Previous] declares `treeMessage` without `tree: true`")),
                issues.toString());
    }

    @Test
    void leafOnlyRequiresAHierarchicalTarget() {
        String yaml = """
                name: ledger
                entities:
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Account, kind: manyToOne, to: Account, leafOnly: true }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("declares no hierarchy")),
                "expected a no-hierarchy issue, got: " + ex.getIssues());
    }

    @Test
    void postingRequiresGuardAndItemsAndKnownReferences() {
        String yaml = """
                name: ledger
                uses:
                  - { model: sales-invoices }
                entities:
                  - name: JournalEntry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, model: sales-invoices }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                    relations:
                      - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                postings:
                  - name: broken
                    event: { onTransition: SalesInvoice, model: sales-invoices, when: "whenever" }
                    creates: JournalEntry
                    backReference: SalesInvoice
                    items:
                      - { nonsuch: "Net" }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("event requires `when:")),
                "expected a when-guard issue, got: " + ex.getIssues());
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("item [nonsuch]")),
                "expected an unknown-item-field issue, got: " + ex.getIssues());
    }

    /**
     * A source with no status lifecycle (a booked payment) posts on its INSERT: {@code onCreate} is a
     * valid trigger and needs no {@code when} status guard.
     */
    @Test
    void postingOnCreateAcceptsALifecycleLessSource() {
        String yaml = """
                name: ledger
                entities:
                  - name: Payment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                  - name: JournalEntry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Payment, kind: manyToOne, to: Payment }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                    relations:
                      - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                postings:
                  - name: paymentPosting
                    event: { onCreate: Payment }
                    creates: JournalEntry
                    backReference: Payment
                    items:
                      - { debit: "Amount" }
                """;
        IntentModel model = IntentParser.parse(yaml);
        assertEquals(1, model.getPostings()
                             .size());
    }

    /**
     * A payment posting whose account column is chosen by a source classifier - #6534. The single
     * {@code items} row is supplied per test.
     */
    private static String conditionalRulePosting(String itemRow) {
        return """
                name: ledger
                entities:
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                  - name: PaymentMethodType
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: PostingRule
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: documentType, type: string }
                    relations:
                      - { name: BankAccount, kind: manyToOne, to: Account }
                      - { name: CashAccount, kind: manyToOne, to: Account }
                      - { name: SuspenseAccount, kind: manyToOne, to: Account }
                  - name: Payment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Method, kind: manyToOne, to: PaymentMethodType, required: true }
                  - name: JournalEntry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Payment, kind: manyToOne, to: Payment }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                      - { name: Account, kind: manyToOne, to: Account, required: true }
                postings:
                  - name: paymentPosting
                    event: { onCreate: Payment }
                    creates: JournalEntry
                    backReference: Payment
                    rule: { entity: PostingRule, match: { documentType: "Payment" } }
                    items:
                      - %s
                """.formatted(itemRow);
    }

    @Test
    void conditionalRuleColumnParses() {
        IntentParser.parse(conditionalRulePosting(
                "{ Account: \"rule(by: Method, cases: { 1: BankAccount, 2: CashAccount }, default: SuspenseAccount)\", debit: \"Amount\" }"));
    }

    @Test
    void conditionalRuleUnknownCaseColumnIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(
                conditionalRulePosting("{ Account: \"rule(by: Method, cases: { 1: Nonsuch })\", debit: \"Amount\" }")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("case column [Nonsuch] is not a field or to-one relation of [PostingRule]")),
                "expected an unknown case-column issue, got: " + ex.getIssues());
    }

    @Test
    void conditionalRuleWithAWhenGuardIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(conditionalRulePosting(
                "{ Account: \"rule(by: Method, cases: { 1: BankAccount })\", debit: \"Amount\", when: \"Amount == 0\" }")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("combines a conditional rule(by: ...) with a when: guard")),
                "expected a conditional+when issue, got: " + ex.getIssues());
    }

    @Test
    void conditionalRuleNonNumericCaseKeyIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(
                conditionalRulePosting("{ Account: \"rule(by: Method, cases: { bank: BankAccount })\", debit: \"Amount\" }")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("case key [bank] must be a number")),
                "expected a non-numeric case-key issue, got: " + ex.getIssues());
    }

    @Test
    void conditionalRuleUnknownClassifierIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(
                conditionalRulePosting("{ Account: \"rule(by: Nonsuch, cases: { 1: BankAccount })\", debit: \"Amount\" }")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("rule(by: Nonsuch) is not a field or to-one relation of the source [Payment]")),
                "expected an unknown-classifier issue, got: " + ex.getIssues());
    }

    /**
     * A determination rule's {@code match} needs a literal that says something (#7180).
     *
     * <p>
     * The value is rendered into the generated posting handler AS an authored Java literal, so a blank
     * one emits a lookup on the empty string - it matches no rule row, and every source document is
     * left silently on the unposted worklist with the parse, the generation and the publish all green.
     * A value omitted outright is already refused as an empty selector (the typed mapping drops a null
     * entry, so the selector is not there at all); both readings now fail where they are authored.
     */
    @Test
    void postingRuleMatchWithNoLiteralIsRejected() {
        String item = "{ Account: rule(BankAccount), debit: \"Amount\" }";
        String blank = conditionalRulePosting(item).replace("match: { documentType: \"Payment\" }", "match: { documentType: \"\" }");
        IntentValidationException blankEx = assertThrows(IntentValidationException.class, () -> IntentParser.parse(blank));
        assertTrue(blankEx.getIssues()
                          .stream()
                          .anyMatch(i -> i.contains("rule.match [documentType] has no value")),
                "expected a blank rule.match issue, got: " + blankEx.getIssues());
        String omitted = conditionalRulePosting(item).replace("match: { documentType: \"Payment\" }", "match: { documentType: }");
        IntentValidationException omittedEx = assertThrows(IntentValidationException.class, () -> IntentParser.parse(omitted));
        assertTrue(omittedEx.getIssues()
                            .stream()
                            .anyMatch(i -> i.contains("rule.match must be a single `column: literal` selector")),
                "expected an empty-selector issue, got: " + omittedEx.getIssues());
        // ...and the authored literal still parses, so nothing written before this changes.
        IntentParser.parse(conditionalRulePosting(item));
    }

    /** The event declares exactly one trigger - onTransition XOR onCreate. */
    @Test
    void postingEventDeclaresExactlyOneTrigger() {
        String yaml = """
                name: ledger
                entities:
                  - name: Payment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: JournalEntry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Payment, kind: manyToOne, to: Payment }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                    relations:
                      - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                postings:
                  - name: doubled
                    event: { onCreate: Payment, onTransition: Payment, when: "Status == 2" }
                    creates: JournalEntry
                    backReference: Payment
                    items:
                      - { debit: "Amount" }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("exactly one trigger")),
                "expected an exactly-one-trigger issue, got: " + ex.getIssues());
    }

    /** An onCreate guard stays optional, but a malformed one is rejected, not silently dropped. */
    @Test
    void postingOnCreateRejectsAMalformedGuard() {
        String yaml = """
                name: ledger
                entities:
                  - name: Payment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: JournalEntry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Payment, kind: manyToOne, to: Payment }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                    relations:
                      - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                postings:
                  - name: paymentPosting
                    event: { onCreate: Payment, when: "whenever" }
                    creates: JournalEntry
                    backReference: Payment
                    items:
                      - { debit: "Amount" }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("must be `<Property> == <numeric value>`")),
                "expected a malformed-guard issue, got: " + ex.getIssues());
    }

    @Test
    void whereStaticOptionFilterParses() {
        String yaml = DEPENDS_ON_HEAD.stripTrailing() + """

                      - { name: HomeCity, kind: manyToOne, to: City, where: { Country: 1 } }
                """;
        IntentModel model = IntentParser.parse(yaml);
        var where = model.getEntities()
                         .get(2)
                         .getRelations()
                         .get(1)
                         .getWhere();
        assertEquals(1, where.size());
        assertEquals(1L, where.get("Country"));
    }

    @Test
    void whereWithUnknownTargetPropertyIsRejected() {
        String yaml = DEPENDS_ON_HEAD.stripTrailing() + """

                      - { name: HomeCity, kind: manyToOne, to: City, where: { region: 1 } }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("where [region] is not a field or to-one relation")),
                "expected an unknown-property issue, got: " + ex.getIssues());
    }

    @Test
    void whereWithMultipleConditionsIsRejected() {
        String yaml = DEPENDS_ON_HEAD.stripTrailing() + """

                      - { name: HomeCity, kind: manyToOne, to: City, where: { Country: 1, name: Sofia } }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("where must be a single")),
                "expected a single-pair issue, got: " + ex.getIssues());
    }

    @Test
    void dependsOnUnknownTriggerRelationIsRejected() {
        String yaml = DEPENDS_ON_HEAD.stripTrailing() + """

                      - { name: City, kind: manyToOne, to: City, dependsOn: { relation: Region, filterBy: country } }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("dependsOn relation [Region] is not a to-one relation")),
                "expected a dangling-trigger issue, got: " + ex.getIssues());
    }

    @Test
    void dependsOnSelfTriggerIsRejected() {
        String yaml = DEPENDS_ON_HEAD.stripTrailing() + """

                      - { name: City, kind: manyToOne, to: City, dependsOn: { relation: City, filterBy: country } }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("cannot reference itself")),
                "expected a self-trigger issue, got: " + ex.getIssues());
    }

    @Test
    void dependsOnUnknownFilterByOnOwnTargetIsRejected() {
        String yaml = DEPENDS_ON_HEAD.stripTrailing() + """

                      - { name: City, kind: manyToOne, to: City, dependsOn: { relation: Country, filterBy: region } }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("filterBy [region] is not a field or to-one relation of [City]")),
                "expected an unknown-filterBy issue, got: " + ex.getIssues());
    }

    @Test
    void dependsOnUnknownValueFromOnTriggerTargetIsRejected() {
        String yaml = DEPENDS_ON_HEAD.stripTrailing() + """

                      - { name: City, kind: manyToOne, to: City, dependsOn: { relation: Country, valueFrom: iso, filterBy: country } }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("valueFrom [iso] is not a field or to-one relation of [Country]")),
                "expected an unknown-valueFrom issue, got: " + ex.getIssues());
    }

    @Test
    void dependsOnRelationWithNeitherValueFromNorFilterByIsRejected() {
        String yaml = DEPENDS_ON_HEAD.stripTrailing() + """

                      - { name: City, kind: manyToOne, to: City, dependsOn: { relation: Country } }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("requires `valueFrom` and/or `filterBy`")),
                "expected a missing-valueFrom/filterBy issue, got: " + ex.getIssues());
    }

    @Test
    void dependsOnFieldRequiresValueFromAndForbidsFilterBy() {
        String yaml = """
                name: shop
                entities:
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: price, type: decimal }
                  - name: OrderItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: price, type: decimal, dependsOn: { relation: Product, filterBy: price } }
                    relations:
                      - { name: Product, kind: manyToOne, to: Product }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("requires `valueFrom`")),
                "expected a missing-valueFrom issue, got: " + ex.getIssues());
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("`filterBy` applies only to a relation")),
                "expected a filterBy-on-field issue, got: " + ex.getIssues());
    }

    /** A multilingual UoM setting with a Bulgarian translation seed. */
    private static final String MULTILINGUAL_HEAD = """
            name: uoms
            languages: [en, bg]
            entities:
              - name: UoM
                kind: setting
                multilingual: true
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
                  - { name: numerator, type: decimal }
            seeds:
              - name: uoms-bg
                entity: UoM
                language: bg
                rows:
                  - { id: 1, name: "Килограм" }
            """;

    @Test
    void multilingualEntityAndLanguageSeedParse() {
        IntentModel model = IntentParser.parse(MULTILINGUAL_HEAD);
        assertTrue(model.getEntities()
                        .get(0)
                        .isMultilingual());
        assertEquals("bg", model.getSeeds()
                                .get(0)
                                .getLanguage());
        assertEquals(java.util.List.of("en", "bg"), model.getLanguages());
    }

    @Test
    void languageSeedOnNonMultilingualEntityIsRejected() {
        String yaml = MULTILINGUAL_HEAD.replace("    multilingual: true\n", "");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("is not multilingual - add `multilingual: true`")),
                "expected a not-multilingual issue, got: " + ex.getIssues());
    }

    @Test
    void languageSeedWithNonTranslatableRowKeyIsRejected() {
        String yaml = MULTILINGUAL_HEAD.replace("name: \"Килограм\"", "name: \"Килограм\", numerator: 5");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("[numerator] which is not the id or a translatable")),
                "expected a non-translatable row-key issue, got: " + ex.getIssues());
    }

    /**
     * #9595: a record has one translation per language - a second row would replace the first on
     * import.
     */
    @Test
    void aRecordTranslatedTwiceIntoOneLanguageIsRejected() {
        String yaml = MULTILINGUAL_HEAD.replace("      - { id: 1, name: \"Килограм\" }\n",
                "      - { id: 1, name: \"Килограм\" }\n      - { id: 1, name: \"Кг\" }\n");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .contains("seed [uoms-bg] translates UoM [1] into [bg] again - a record has one translation per language"),
                "expected a duplicate-translation issue, got: " + ex.getIssues());
    }

    @Test
    void aRecordTranslatedIntoOneLanguageByTwoSeedsIsRejected() {
        String yaml = MULTILINGUAL_HEAD + """
                  - name: uoms-bg-more
                    entity: UoM
                    language: bg
                    rows:
                      - { id: 1, name: "Кг" }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .contains("seed [uoms-bg-more] translates UoM [1] into [bg] again - seed [uoms-bg] already does"
                             + " - a record has one translation per language"),
                "expected a duplicate-translation issue across seeds, got: " + ex.getIssues());
    }

    @Test
    void aRecordTranslatedIntoTwoLanguagesParses() {
        IntentModel model = IntentParser.parse(MULTILINGUAL_HEAD.replace("languages: [en, bg]", "languages: [en, bg, de]") + """
                  - name: uoms-de
                    entity: UoM
                    language: de
                    rows:
                      - { id: 1, name: "Kilogramm" }
                """);
        assertEquals(2, model.getSeeds()
                             .size());
    }

    /** #9595: a translation of a record no base seed creates translates nothing. */
    @Test
    void aTranslationOfARecordTheBaseSeedDoesNotDeclareIsRejected() {
        String yaml = MULTILINGUAL_HEAD.replace("""
                seeds:
                """, """
                seeds:
                  - name: uoms
                    entity: UoM
                    rows:
                      - { id: 2, name: Kilogram }
                """);
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .contains("seed [uoms-bg] translates UoM [1], which no base seed of UoM declares"
                             + " - add the row to the base seed or remove the translation"),
                "expected an unknown-record issue, got: " + ex.getIssues());
        IntentParser.parse(yaml.replace("{ id: 2, name: Kilogram }", "{ id: 1, name: Kilogram }"));
    }

    @Test
    void malformedLanguageCodesAreRejected() {
        String yaml = MULTILINGUAL_HEAD.replace("languages: [en, bg]", "languages: [en, Bulgarian]")
                                       .replace("language: bg", "language: BG");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("languages entry [Bulgarian]")),
                "expected a languages-entry issue, got: " + ex.getIssues());
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("language [BG] must be a two-letter lowercase language code")),
                "expected a seed-language issue, got: " + ex.getIssues());
    }

    /**
     * #8795: a data-language code is two letters, as long as the language table's column - a
     * three-letter code or a locale tag used to pass the parser and fail only when the seed was
     * imported.
     */
    @Test
    void aLanguageCodeIsTwoLetters() {
        for (String code : java.util.List.of("fil", "bg-BG", "b")) {
            String yaml = MULTILINGUAL_HEAD.replace("languages: [en, bg]", "languages: [en, " + code + "]")
                                           .replace("language: bg", "language: " + code);
            IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
            assertTrue(ex.getIssues()
                         .contains("seed [uoms-bg] language [" + code + "] must be a two-letter lowercase language code (e.g. bg)"),
                    "expected the seed's code refused, got: " + ex.getIssues());
            assertTrue(ex.getIssues()
                         .contains("languages entry [" + code + "] must be a two-letter lowercase language code (e.g. en, bg)"),
                    "expected the languages entry refused, got: " + ex.getIssues());
        }
    }

    @Test
    void fileSeedParsesAndRootLevelOrAbsolutePathsAreRejected() {
        String head = """
                name: countries
                entities:
                  - name: Country
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true }
                seeds:
                  - name: countries
                    entity: Country
                """;
        // A subfolder path with no inline rows is the valid shape for a large authored data set.
        IntentModel model = IntentParser.parse(head.stripTrailing() + "\n    file: data/countries.csv\n");
        assertEquals("data/countries.csv", model.getSeeds()
                                                .get(0)
                                                .getFile());

        // A root-level file would be scrubbed by the intent regeneration - rejected with guidance.
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(head.stripTrailing() + "\n    file: countries.csv\n"));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("must live in a subfolder")),
                "expected a subfolder issue, got: " + ex.getIssues());

        // Absolute / escaping paths are rejected.
        ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(head.stripTrailing() + "\n    file: /countries/data.csv\n"));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("must be a project-relative path")),
                "expected a relative-path issue, got: " + ex.getIssues());

        // file and inline rows are mutually exclusive.
        ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(head.stripTrailing() + """

                    file: data/countries.csv
                    rows:
                      - { id: 1, name: Afghanistan }
                """));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("declares both `file` and inline `rows`")),
                "expected a mutual-exclusion issue, got: " + ex.getIssues());
    }

    @Test
    void dependsOnOnEntityStatusRelationIsRejected() {
        String yaml = DEPENDS_ON_HEAD.stripTrailing()
                + """

                              - { name: City, kind: manyToOne, to: City, function: EntityStatus, dependsOn: { relation: Country, filterBy: country } }
                        """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("EntityStatus (a read-only badge) so it cannot declare dependsOn")),
                "expected an EntityStatus-dependent issue, got: " + ex.getIssues());
    }

    private static final String WIDGET_HEAD = """
            name: sales
            entities:
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: issuedOn, type: date }
                  - { name: total, type: decimal }
            reports:
              - name: RevenueByMonth
                source: Invoice
                dimensions: ["month(issuedOn)"]
                measures: ["sum(total)"]
                widget:
                  value: "sum(total)"
                  at: { "month(issuedOn)": now }
            """;

    @Test
    void reportWidgetParses() {
        IntentModel model = IntentParser.parse(WIDGET_HEAD);
        assertEquals("sum(total)", model.getReports()
                                        .get(0)
                                        .getWidget()
                                        .getValue());
        assertEquals("now", model.getReports()
                                 .get(0)
                                 .getWidget()
                                 .getAt()
                                 .get("month(issuedOn)"));
    }

    /**
     * The dashboard runs a tile's report with no parameter of its own, so every parameter of a widget
     * report declares the initial the tile runs with (#8749).
     */
    @Test
    void widgetOnAReportWithAParameterWithoutInitialIsRejected() {
        String yaml = WIDGET_HEAD.replace("    widget:", "    parameters:\n      - { name: since, target: issuedOn, op: ge }\n    widget:");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains(
                             "runs the report on the dashboard without its parameters, but parameter [since] has no initial")),
                "expected a widget-without-parameter-values issue, got: " + ex.getIssues());
    }

    @Test
    void widgetOnAReportWhoseParametersDeclareAnInitialParses() {
        String yaml = WIDGET_HEAD.replace("    widget:",
                "    parameters:\n      - { name: since, target: issuedOn, op: ge, initial: \"2020-01-01\" }\n    widget:");
        assertEquals("2020-01-01", IntentParser.parse(yaml)
                                               .getReports()
                                               .get(0)
                                               .getParameters()
                                               .get(0)
                                               .getInitial());
    }

    @Test
    void widgetOnAPeriodReportWithACustomDefaultIsRejected() {
        String yaml = WIDGET_HEAD.replace("    widget:", "    period: { target: issuedOn, default: custom }\n    widget:");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("parameter [fromDate] has no initial")),
                "expected the custom window's bounds to be refused, got: " + ex.getIssues());
    }

    @Test
    void widgetOnAPeriodReportWithAPresetDefaultParses() {
        String yaml = WIDGET_HEAD.replace("    widget:", "    period: { target: issuedOn, default: last30Days }\n    widget:");
        assertEquals(2, IntentParser.parse(yaml)
                                    .getReports()
                                    .get(0)
                                    .getParameters()
                                    .size());
    }

    @Test
    void widgetValueMustNameADeclaredMeasure() {
        String yaml = WIDGET_HEAD.replace("value: \"sum(total)\"", "value: \"avg(total)\"");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("does not name a declared measure")),
                "expected an unknown-measure issue, got: " + ex.getIssues());
    }

    @Test
    void widgetPinMustNameADeclaredDimension() {
        String yaml = WIDGET_HEAD.replace("at: { \"month(issuedOn)\": now }", "at: { \"year(issuedOn)\": now }");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("pins unknown dimension [year(issuedOn)]")),
                "expected an unknown-dimension issue, got: " + ex.getIssues());
    }

    @Test
    void widgetUnknownKindIsRejected() {
        String yaml = WIDGET_HEAD.replace("value: \"sum(total)\"", "kind: gauge");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("unknown kind [gauge]")),
                "expected an unknown-kind issue, got: " + ex.getIssues());
    }

    @Test
    void widgetLimitIsListOnly() {
        String yaml = WIDGET_HEAD.stripTrailing() + "\n      limit: 5\n";
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("must not declare `limit`")),
                "expected a limit-misuse issue, got: " + ex.getIssues());
    }

    @Test
    void widgetValueOnCountKindIsRejected() {
        String yaml = WIDGET_HEAD.replace("widget:", "widget:\n      kind: count");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("must not declare `value`")),
                "expected a value-on-count issue, got: " + ex.getIssues());
    }

    @Test
    void countWidgetOnAnAggregatingReportNeedsACountMeasure() {
        // The report yields one row per group, so counting rows shows the number of statuses, not the
        // number of records (dirigible #7102) - the tile has nothing honest to show without count(*).
        String yaml = WIDGET_HEAD.replace("value: \"sum(total)\"", "kind: count");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("of kind [count] needs a `count(*)` measure to sum")),
                "expected a count-over-aggregate issue, got: " + ex.getIssues());
    }

    @Test
    void countWidgetOnAnAggregatingReportAcceptsADeclaredCountMeasure() {
        String yaml = WIDGET_HEAD.replace("measures: [\"sum(total)\"]", "measures: [\"count(*)\", \"sum(total)\"]")
                                 .replace("value: \"sum(total)\"", "kind: count");
        IntentModel model = IntentParser.parse(yaml);
        assertEquals("count(*)", model.getReports()
                                      .get(0)
                                      .getCountMeasure());
    }

    @Test
    void countWidgetOnAnUnaggregatedReportNeedsNoMeasure() {
        // One row is one record there, so the count endpoint is right and nothing is required.
        String yaml = WIDGET_HEAD.replace("measures: [\"sum(total)\"]", "")
                                 .replace("value: \"sum(total)\"", "kind: count");
        IntentModel model = IntentParser.parse(yaml);
        assertFalse(model.getReports()
                         .get(0)
                         .isAggregated());
    }

    /** A report widget of kind list: the shape that may carry a size. */
    private static String listWidget(String extras) {
        return WIDGET_HEAD.replace("    widget:\n      value: \"sum(total)\"\n      at: { \"month(issuedOn)\": now }\n",
                "    widget: { kind: list" + extras + " }\n");
    }

    /** The custom page widget (SalesFunnel) with extra keys; the kpi (SystemHealth) is the first. */
    private static String pageWidget(String extras) {
        return CUSTOM_WIDGET_HEAD.replace("    url: /services/web/sales/custom/funnel/index.html\n",
                "    url: /services/web/sales/custom/funnel/index.html\n" + extras);
    }

    @Test
    void widgetPlacementKeysParseOnAReportWidgetAndACustomWidget() {
        WidgetIntent widget = IntentParser.parse(listWidget(", section: Sales, order: 3, size: full"))
                                          .getReports()
                                          .get(0)
                                          .getWidget();
        assertEquals("Sales", widget.getSection());
        assertEquals(3, widget.getOrder());
        assertEquals("full", widget.getSize());

        CustomWidgetIntent custom = IntentParser.parse(pageWidget("    section: Health\n    order: 1\n    size: narrow\n"))
                                                .getWidgets()
                                                .get(1);
        assertEquals("Health", custom.getSection());
        assertEquals(1, custom.getOrder());
        assertEquals("narrow", custom.getSize());
    }

    @Test
    void aWidgetSizeOutsideTheVocabularyIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(listWidget(", size: huge")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("report [RevenueByMonth] widget has unknown size [huge]")),
                "expected an unknown-size issue, got: " + ex.getIssues());

        ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(pageWidget("    size: huge\n")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("widget [SalesFunnel] has unknown size [huge]")),
                "expected an unknown-size issue, got: " + ex.getIssues());
    }

    @Test
    void aSizeOnANumberTileIsRejected() {
        for (String widget : List.of("kind: count", "kind: value, value: \"sum(total)\"", "value: \"sum(total)\"")) {
            String yaml = WIDGET_HEAD
                                     .replace("    widget:\n      value: \"sum(total)\"\n      at: { \"month(issuedOn)\": now }\n",
                                             "    widget: { " + widget + ", size: wide }\n")
                                     .replace("measures: [\"sum(total)\"]", "measures: [\"count(*)\", \"sum(total)\"]");
            IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml), widget);
            assertTrue(ex.getIssues()
                         .stream()
                         .anyMatch(i -> i.contains("declares `size`, which applies to list, chart and page widgets")),
                    "expected a size-on-number-tile issue for [" + widget + "], got: " + ex.getIssues());
        }
        String custom = CUSTOM_WIDGET_HEAD.replace("    icon: activity\n", "    icon: activity\n    size: wide\n");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(custom));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("widget [SystemHealth] declares `size`")),
                "expected a size-on-kpi issue, got: " + ex.getIssues());
    }

    @Test
    void aBlankWidgetSectionIsRejected() {
        String yaml = WIDGET_HEAD.stripTrailing() + "\n      section: \"  \"\n";
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("has a blank section")),
                "expected a blank-section issue, got: " + ex.getIssues());
    }

    @Test
    void aNonIntegerWidgetOrderIsRejected() {
        String yaml = WIDGET_HEAD.stripTrailing() + "\n      order: first\n";
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("wrong type")),
                "expected a wrong-type issue, got: " + ex.getIssues());
        String fractional = WIDGET_HEAD.stripTrailing() + "\n      order: 1.5\n";
        assertThrows(IntentValidationException.class, () -> IntentParser.parse(fractional));
    }

    @Test
    void theRetiredReportDashboardKeyIsRefusedWithWhatReplacesIt() {
        String yaml = WIDGET_HEAD.replace("    source: Invoice\n", "    source: Invoice\n    dashboard: false\n");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("report [RevenueByMonth] declares `dashboard` - removed in #8916")
                             && i.contains("only through `widget:` with a `section:`")),
                "expected the retired-key issue, got: " + ex.getIssues());
    }

    @Test
    void aChartWidgetNeedsTheReportToDeclareAChart() {
        String widgetOnly = WIDGET_HEAD.replace("    widget:\n      value: \"sum(total)\"\n      at: { \"month(issuedOn)\": now }\n",
                "    widget: { kind: chart, section: Sales }\n");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(widgetOnly));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("of kind [chart] needs the report to declare `chart:`")),
                "expected a chart-less-report issue, got: " + ex.getIssues());

        IntentModel model = IntentParser.parse(widgetOnly.replace("    widget:", "    chart: bar\n    widget:"));
        assertEquals("chart", model.getReports()
                                   .get(0)
                                   .getWidget()
                                   .getKind());
    }

    @Test
    void aChartWidgetOnAReportWithAParameterWithoutInitialParses() {
        // The tile embeds the report's own page, which shows the parameter inputs itself.
        String yaml = WIDGET_HEAD.replace("    widget:\n      value: \"sum(total)\"\n      at: { \"month(issuedOn)\": now }\n",
                "    chart: bar\n    parameters:\n      - { name: since, target: issuedOn, op: ge }\n    widget: { kind: chart, section: Sales }\n");
        assertEquals("chart", IntentParser.parse(yaml)
                                          .getReports()
                                          .get(0)
                                          .getWidget()
                                          .getKind());
    }

    private static final String CUSTOM_WIDGET_HEAD = """
            name: sales
            entities:
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
            widgets:
              - name: SystemHealth
                kind: kpi
                url: /services/js/sales/custom/health.js
                label: System Health
                icon: activity
              - name: SalesFunnel
                kind: page
                url: /services/web/sales/custom/funnel/index.html
            """;

    @Test
    void customWidgetsParse() {
        IntentModel model = IntentParser.parse(CUSTOM_WIDGET_HEAD);
        assertEquals(2, model.getWidgets()
                             .size());
        assertEquals("kpi", model.getWidgets()
                                 .get(0)
                                 .getKind());
        assertEquals("/services/web/sales/custom/funnel/index.html", model.getWidgets()
                                                                          .get(1)
                                                                          .getUrl());
    }

    @Test
    void customWidgetWithoutUrlIsRejected() {
        String yaml = CUSTOM_WIDGET_HEAD.replace("    url: /services/js/sales/custom/health.js\n", "");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("widget [SystemHealth] has no url")),
                "expected a missing-url issue, got: " + ex.getIssues());
    }

    @Test
    void customWidgetWithCrossOriginUrlIsRejected() {
        String yaml = CUSTOM_WIDGET_HEAD.replace("/services/js/sales/custom/health.js", "https://example.com/kpi");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("url must be a same-origin path")),
                "expected a same-origin issue, got: " + ex.getIssues());
    }

    @Test
    void customWidgetWithUnknownKindIsRejected() {
        String yaml = CUSTOM_WIDGET_HEAD.replace("kind: kpi", "kind: chart");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("has unknown kind [chart]")),
                "expected an unknown-kind issue, got: " + ex.getIssues());
    }

    private static final String SCHEDULE_GEN_HEAD = """
            name: hr
            entities:
              - name: Employee
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: status, type: string }
              - name: EmployeeTimesheet
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee }
            schedules:
              - name: monthly-timesheets
                cron: "0 0 1 1 * ?"
                entity: Employee
            """;

    @Test
    void scheduleGenerateParsesWithoutIssues() {
        String yaml = SCHEDULE_GEN_HEAD + """
                    generate:
                      to: EmployeeTimesheet
                      map:
                        Employee: id
                """;
        // A well-formed scheduled generation validates cleanly (no exception).
        IntentParser.parse(yaml);
    }

    @Test
    void scheduleMayBothNotifyAndGenerate() {
        // Issue #7276: one tick that BOTH mails and records what it sent - what a reminder history
        // needs to reflect the automated sends, not only the manual clicks.
        String yaml = SCHEDULE_GEN_HEAD + """
                    notify:
                      to: status
                      subject: "x"
                      body: "y"
                    generate:
                      to: EmployeeTimesheet
                      unique: [Employee]
                      map:
                        Employee: id
                """;
        IntentParser.parse(yaml);
    }

    @Test
    void scheduleThatNotifiesAndGeneratesWithoutUniqueIsRejected() {
        // Without the natural key the combined tick re-mails every matched row on every tick and
        // writes another record beside each send - the failure the combined form exists to remove.
        String yaml = SCHEDULE_GEN_HEAD + """
                    notify:
                      to: status
                      subject: "x"
                      body: "y"
                    generate:
                      to: EmployeeTimesheet
                      map:
                        Employee: id
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("both notify and generate but no generate unique")),
                "expected a missing-unique issue, got: " + ex.getIssues());
    }

    @Test
    void scheduleWithNoActionIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(SCHEDULE_GEN_HEAD));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("has no action")),
                "expected a no-action issue, got: " + ex.getIssues());
    }

    @Test
    void scheduleGenerateWithUnknownTargetIsRejected() {
        String yaml = SCHEDULE_GEN_HEAD + """
                    generate:
                      to: Nonexistent
                      map:
                        Employee: id
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("generate to references unknown entity [Nonexistent]")),
                "expected an unknown-target issue, got: " + ex.getIssues());
    }

    @Test
    void scheduleGenerateWithItemsIsRejected() {
        String yaml = SCHEDULE_GEN_HEAD + """
                    generate:
                      to: EmployeeTimesheet
                      map:
                        Employee: id
                      items:
                        from: Employee
                        to: EmployeeTimesheet
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("item cloning is not supported for a scheduled generation")),
                "expected an items-not-supported issue, got: " + ex.getIssues());
    }

    @Test
    void scheduleGenerateWithBadMapSourceIsRejected() {
        String yaml = SCHEDULE_GEN_HEAD + """
                    generate:
                      to: EmployeeTimesheet
                      map:
                        Employee: nonexistentField
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("generate map source [nonexistentField] is not a field or to-one relation of [Employee]")),
                "expected a bad-map-source issue, got: " + ex.getIssues());
    }

    /**
     * A consumer model that owns the created rows and reaches a source entity ({@code Project}) in a
     * declared {@code uses:} model. The generate block is appended per test.
     */
    private static final String CROSS_SCHEDULE_HEAD = """
            name: timesheets
            uses:
              - { model: projects }
            entities:
              - name: ProjectTimesheet
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: period, type: date }
              - name: EmployeeTimesheet
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: ProjectTimesheet, kind: manyToOne, to: ProjectTimesheet }
            schedules:
              - name: monthly-project-timesheets
                cron: "0 0 2 1 * ?"
                entity: Project
                model: projects
                where:
                  - { field: Status, op: eq, value: 2 }
            """;

    @Test
    void crossModelScheduleSourceParsesWhenModelIsDeclared() {
        // The source Project is not a local entity, but its model is a declared uses: alias - so the
        // local entity check is skipped and its where/map fields validate at generation time, not here.
        String yaml = CROSS_SCHEDULE_HEAD + """
                    generate:
                      to: ProjectTimesheet
                      map:
                        Period: now
                      children:
                        - to: EmployeeTimesheet
                          parent: ProjectTimesheet
                          forEach:
                            entity: EmployeeProjectAssignment
                            model: projects
                            match: { Project: id }
                          map: { Employee: Employee }
                """;
        IntentParser.parse(yaml);
    }

    @Test
    void crossModelScheduleSourceToUndeclaredModelIsRejected() {
        String yaml = """
                name: timesheets
                entities:
                  - name: ProjectTimesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: period, type: date }
                schedules:
                  - name: monthly-project-timesheets
                    cron: "0 0 2 1 * ?"
                    entity: Project
                    model: projects
                    generate:
                      to: ProjectTimesheet
                      map: { Period: now }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("source model [projects] is not a declared uses: alias")),
                "expected an undeclared-source-model issue, got: " + ex.getIssues());
    }

    @Test
    void crossModelScheduleSourceMayNotify() {
        String yaml = """
                name: timesheets
                uses:
                  - { model: projects }
                entities:
                  - name: ProjectTimesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                schedules:
                  - name: nudge
                    cron: "0 0 2 1 * ?"
                    entity: Project
                    model: projects
                    notify:
                      to: contactEmail
                      subject: "x"
                      body: "y"
                """;
        // The source's fields are the owner's, resolved at generation against its .model (#7030) - the
        // same split validation the where / map references use. See CrossModelScheduleNotifyIntentTest
        // for what only the owner can supply and is therefore still refused.
        assertEquals("contactEmail", IntentParser.parse(yaml)
                                                 .getSchedules()
                                                 .get(0)
                                                 .getNotify()
                                                 .getTo());
    }

    @Test
    void crossModelForEachToUndeclaredModelIsRejected() {
        String yaml = CROSS_SCHEDULE_HEAD + """
                    generate:
                      to: ProjectTimesheet
                      map: { Period: now }
                      children:
                        - to: EmployeeTimesheet
                          parent: ProjectTimesheet
                          forEach:
                            entity: EmployeeProjectAssignment
                            model: staffing
                            match: { Project: id }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("forEach model [staffing] is not a declared uses: alias")),
                "expected an undeclared-forEach-model issue, got: " + ex.getIssues());
    }

    /** A complete personalized model built line by line - no text-block margin surprises. */
    private static String personalYaml(String employeeExtra, String requestFields, String requestRelations) {
        return "name: hr\n" //
                + "entities:\n" //
                + "  - name: Employee\n" //
                + employeeExtra //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "      - { name: name, type: string, required: true, length: 200 }\n" //
                + "      - { name: email, type: string, required: true, unique: true, length: 320 }\n" //
                + "  - name: VacationRequest\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + requestFields //
                + requestRelations;
    }

    private static final String OWNER_RELATION =
            "    relations:\n" + "      - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }\n";

    @Test
    void identityAndPersonalParseWithoutIssues() {
        IntentParser.parse(
                personalYaml("    identity: email\n", "      - { name: dailyRate, type: decimal, sensitive: true }\n", OWNER_RELATION));
    }

    /**
     * A keyed aggregate over a sensitive source field materialises that hidden figure into ANOTHER
     * entity, so the target field is auto-marked sensitive when the target itself is personal-surfaced
     * - the same leak class the rollup / {@code aggregate: true} propagation closes, one entity further
     * out (the {@code aggregates:} keyword arrived after that pass and was not covered by it).
     */
    private static String aggregateSensitiveYaml(String targetRelations) {
        return "name: hr\n" //
                + "entities:\n" //
                + "  - name: Employee\n" //
                + "    identity: email\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "      - { name: email, type: string, required: true, unique: true, length: 320 }\n" //
                + "  - name: Payout\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "      - { name: amount, type: decimal, sensitive: true }\n" //
                + "    relations:\n" //
                + "      - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }\n" //
                + "  - name: PayoutTotal\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "      - { name: total, type: decimal }\n" //
                + targetRelations //
                + "aggregates:\n" //
                + "  - name: payoutTotal\n" //
                + "    of: Payout\n" //
                + "    op: sum\n" //
                + "    sum: amount\n" //
                + "    by: [Employee]\n" //
                + "    into: PayoutTotal\n" //
                + "    field: total\n";
    }

    private static boolean isSensitive(IntentModel model, String entity, String field) {
        return model.getEntities()
                    .stream()
                    .filter(e -> entity.equals(e.getName()))
                    .flatMap(e -> e.getFields()
                                   .stream())
                    .filter(f -> field.equals(f.getName()))
                    .anyMatch(org.eclipse.dirigible.components.intent.model.FieldIntent::isSensitive);
    }

    @Test
    void aggregateTargetOfASensitiveSourceIsScrubbedOnAPersonalTarget() {
        IntentModel model = IntentParser.parse(aggregateSensitiveYaml(
                "    relations:\n" + "      - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }\n"));
        assertTrue(isSensitive(model, "PayoutTotal", "total"),
                "an aggregates: target summing a sensitive source field must be auto-marked sensitive when the target is personal-surfaced");
    }

    @Test
    void aggregateTargetWithoutAPersonalSurfaceKeepsTheAuthoredVisibility() {
        IntentModel model = IntentParser.parse(
                aggregateSensitiveYaml("    relations:\n" + "      - { name: Employee, kind: manyToOne, to: Employee }\n"));
        assertTrue(!isSensitive(model, "PayoutTotal", "total"),
                "a target with no personal surface has nothing to leak - the authored visibility stands");
    }

    @Test
    void identityMustNameAnOwnStringField() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(personalYaml("    identity: mail\n", "", OWNER_RELATION)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("does not name a field")),
                "expected an unknown-field issue, got: " + ex.getIssues());

        IntentValidationException ex2 = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(personalYaml("    identity: id\n", "", OWNER_RELATION)));
        assertTrue(ex2.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("must be a string field")),
                "expected a non-string issue, got: " + ex2.getIssues());
    }

    @Test
    void personalRequiresAnIdentityOnItsTarget() {
        IntentValidationException ex =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(personalYaml("", "", OWNER_RELATION)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("declares no identity")),
                "expected a no-identity issue, got: " + ex.getIssues());
    }

    @Test
    void sensitiveIsRejectedOnThePrimaryKeyAndTheIdentityField() {
        String pk = personalYaml("    identity: email\n", "", OWNER_RELATION).replace("primaryKey: true, generated: true }",
                "primaryKey: true, generated: true, sensitive: true }");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(pk));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("primary key so it cannot be sensitive")),
                "expected a pk-sensitive issue, got: " + ex.getIssues());

        String idf = personalYaml("    identity: email\n", "", OWNER_RELATION).replace("unique: true, length: 320 }",
                "unique: true, length: 320, sensitive: true }");
        IntentValidationException ex2 = assertThrows(IntentValidationException.class, () -> IntentParser.parse(idf));
        assertTrue(ex2.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("identity field so it cannot be sensitive")),
                "expected an identity-sensitive issue, got: " + ex2.getIssues());
    }

    @Test
    void onlyOnePersonalRelationIsAllowed() {
        String relations = "    relations:\n" + "      - { name: Employee, kind: manyToOne, to: Employee, personal: true }\n"
                + "      - { name: Substitute, kind: manyToOne, to: Employee, personal: true }\n";
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(personalYaml("    identity: email\n", "", relations)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("exactly one owner is allowed")),
                "expected a single-owner issue, got: " + ex.getIssues());
    }

    @Test
    void labelParsesAndComposesButRejectsBadTokens() {
        // A valid label with a literal, a field, a formatted field, and a one-hop relation token.
        IntentParser.parse(personalYaml("    identity: email\n", "      - { name: fromDate, type: date }\n",
                "    label: \"{fromDate|yyyy MMMM} - {Employee.name}\"\n" + OWNER_RELATION));

        // An unknown own-field token is rejected.
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(personalYaml("    identity: email\n", "", "    label: \"{missing}\"\n" + OWNER_RELATION)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("does not name a field")),
                "expected an unknown-token issue, got: " + ex.getIssues());

        // A label next to an authored name field is redundant.
        IntentValidationException ex2 =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(personalYaml("    identity: email\n",
                        "      - { name: name, type: string, length: 100 }\n", "    label: \"{name}\"\n" + OWNER_RELATION)));
        assertTrue(ex2.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("redundant")),
                "expected a redundant-label issue, got: " + ex2.getIssues());

        // A sensitive field must never leak into the label.
        IntentValidationException ex3 =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(personalYaml("    identity: email\n",
                        "      - { name: rate, type: decimal, sensitive: true }\n", "    label: \"{rate}\"\n" + OWNER_RELATION)));
        assertTrue(ex3.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("sensitive")),
                "expected a sensitive-token issue, got: " + ex3.getIssues());

        // Two hops are rejected with the compose hint.
        IntentValidationException ex4 = assertThrows(IntentValidationException.class, () -> IntentParser.parse(
                personalYaml("    identity: email\n", "", "    label: \"{Employee.manager.name}\"\n" + OWNER_RELATION)));
        assertTrue(ex4.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("deeper than one relation hop")),
                "expected a depth issue, got: " + ex4.getIssues());
    }

    @Test
    void scheduleGenerateChildrenValidate() {
        String head = "name: hr\n" //
                + "entities:\n" //
                + "  - name: Person\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "      - { name: name, type: string, required: true, length: 200 }\n" //
                + "  - name: Claim\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "    relations:\n" //
                + "      - { name: Person, kind: manyToOne, to: Person }\n" //
                + "  - name: ClaimLine\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "      - { name: day, type: date }\n" //
                + "schedules:\n" //
                + "  - name: monthly\n" //
                + "    cron: \"0 0 4 1 * *\"\n" //
                + "    entity: Person\n" //
                + "    generate:\n" //
                + "      to: Claim\n" //
                + "      map: { Person: id }\n" //
                + "      children:\n";
        // A well-formed days child validates cleanly.
        IntentParser.parse(head //
                + "        - to: ClaimLine\n" //
                + "          parent: Claim\n" //
                + "          forEach: { days: workingDays }\n" //
                + "          dayField: day\n");
        // days without a dayField is rejected.
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(head //
                + "        - to: ClaimLine\n" //
                + "          parent: Claim\n" //
                + "          forEach: { days: workingDays }\n"));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("no dayField")),
                "expected a dayField issue, got: " + ex.getIssues());
        // an entity forEach without match is rejected.
        IntentValidationException ex2 = assertThrows(IntentValidationException.class, () -> IntentParser.parse(head //
                + "        - to: ClaimLine\n" //
                + "          parent: Claim\n" //
                + "          forEach: { entity: Person }\n"));
        assertTrue(ex2.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("requires a match")),
                "expected a match issue, got: " + ex2.getIssues());
        // #8491: a row rule over the collection row and one relation hop, and onRefused: skip, parse.
        String claims = head //
                + "        - to: ClaimLine\n" //
                + "          parent: Claim\n" //
                + "          forEach: { entity: Claim, match: { Person: id } }\n";
        IntentParser.parse(claims //
                + "          where:\n" //
                + "            - { field: Person.name, op: ne, value: x }\n" //
                + "            - { field: id, op: gt, value: 0 }\n" //
                + "          onRefused: skip\n");
        // A hop through no relation, a field the target lacks, an unknown onRefused, and a rule on a days
        // child are each refused.
        IntentValidationException ex3 = assertThrows(IntentValidationException.class, () -> IntentParser.parse(claims //
                + "          where:\n" //
                + "            - { field: Owner.name, op: eq, value: x }\n" //
                + "            - { field: Person.age, op: eq, value: 1 }\n" //
                + "          onRefused: ignore\n"));
        assertTrue(ex3.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("names no to-one relation [Owner]")),
                "expected a relation issue, got: " + ex3.getIssues());
        assertTrue(ex3.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("reads [age], which is not a field of [Person]")),
                "expected a target-field issue, got: " + ex3.getIssues());
        assertTrue(ex3.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("onRefused [ignore] is not supported")),
                "expected an onRefused issue, got: " + ex3.getIssues());
        IntentValidationException ex4 = assertThrows(IntentValidationException.class, () -> IntentParser.parse(head //
                + "        - to: ClaimLine\n" //
                + "          parent: Claim\n" //
                + "          forEach: { days: workingDays }\n" //
                + "          dayField: day\n" //
                + "          where: [ { field: day, op: eq, value: CURRENT_DATE } ]\n"));
        assertTrue(ex4.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("where needs forEach entity")),
                "expected a days-rule issue, got: " + ex4.getIssues());
    }

    private static final String CHAT_HEAD = """
            name: services
            entities:
              - name: Case
                function: Document
                documentItemsLayout: chat
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string }
              - name: CaseMessage
                function: DocumentItem
            """;

    @Test
    void chatDocumentWithABodyFieldAndAuditParses() {
        String yaml = CHAT_HEAD + """
                    audit: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: body, type: text, messageBody: true }
                    relations:
                      - { name: Case, kind: manyToOne, to: Case, composition: true, required: true }
                """;
        IntentModel model = IntentParser.parse(yaml);
        assertEquals("chat", model.getEntities()
                                  .get(0)
                                  .getDocumentItemsLayout());
    }

    @Test
    void chatDocumentRejectsUnknownLayoutAndMissingBodyOrAudit() {
        // Unknown layout value.
        String badLayout = CHAT_HEAD.replace("documentItemsLayout: chat", "documentItemsLayout: timeline") + """
                    audit: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: body, type: text, messageBody: true }
                    relations:
                      - { name: Case, kind: manyToOne, to: Case, composition: true, required: true }
                """;
        assertTrue(assertThrows(IntentValidationException.class, () -> IntentParser.parse(badLayout)).getIssues()
                                                                                                     .stream()
                                                                                                     .anyMatch(i -> i.contains(
                                                                                                             "unknown documentItemsLayout")));

        // No messageBody field + no audit on the items child.
        String noBody = CHAT_HEAD + """
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: body, type: text }
                    relations:
                      - { name: Case, kind: manyToOne, to: Case, composition: true, required: true }
                """;
        List<String> issues = assertThrows(IntentValidationException.class, () -> IntentParser.parse(noBody)).getIssues();
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("messageBody")),
                "expected a messageBody issue, got: " + issues);
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("audit: true")),
                "expected an audit issue, got: " + issues);
    }

    @Test
    void chatDocumentRejectsAnItemsChildThatIsAlsoACalendar() {
        // Both render the line items (#6482), so declaring both leaves it undecidable which pane wins.
        String yaml = CHAT_HEAD + """
                    audit: true
                    view: calendar
                    calendar: { start: sentOn }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: body, type: text, messageBody: true }
                      - { name: sentOn, type: date }
                    relations:
                      - { name: Case, kind: manyToOne, to: Case, composition: true, required: true }
                """;
        List<String> issues = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml)).getIssues();
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("both render the line items")),
                "expected a chat-vs-calendar issue, got: " + issues);
    }

    /**
     * A guard's non-blocking outcomes each need their own companion key, and a companion belonging to
     * another outcome is an authoring mistake worth failing on: the write would look guarded and do
     * nothing.
     */
    private static String guardYaml(String guardBody) {
        return "name: sales\n" //
                + "entities:\n" //
                + "  - name: Customer\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "  - name: Order\n" //
                + "    fields:\n" //
                + "      - { name: id,           type: integer, primaryKey: true, generated: true }\n" //
                + "      - { name: amount,       type: decimal }\n" //
                + "      - { name: withinCredit, type: boolean }\n" //
                + "      - { name: note,         type: string, length: 40 }\n" //
                + "    relations:\n" //
                + "      - { name: Customer, kind: manyToOne, to: Customer }\n" //
                + "    checks:\n" //
                + "      - kind: guard\n" //
                + "        aggregate: exposure\n" //
                + "        minimum: 0\n" //
                + "        message: Over the limit\n" //
                + guardBody //
                + "  - name: Exposure\n" //
                + "    fields:\n" //
                + "      - { name: id,    type: integer, primaryKey: true, generated: true }\n" //
                + "      - { name: total, type: decimal }\n" //
                + "    relations:\n" //
                + "      - { name: Customer, kind: manyToOne, to: Customer }\n" //
                + "aggregates:\n" //
                + "  - name: exposure\n" //
                + "    of: Order\n" //
                + "    op: sum\n" //
                + "    sum: amount\n" //
                + "    by: [Customer]\n" //
                + "    into: Exposure\n" //
                + "    field: total\n";
    }

    private static List<String> guardIssues(String guardBody) {
        return assertThrows(IntentValidationException.class, () -> IntentParser.parse(guardYaml(guardBody))).getIssues();
    }

    @Test
    void guardOutcomeTaskRequiresABooleanMarker() {
        // A well-formed task guard parses.
        IntentParser.parse(guardYaml("        outcome: task\n" + "        marker: withinCredit\n"));

        assertTrue(guardIssues("        outcome: task\n").stream()
                                                         .anyMatch(i -> i.contains("requires `marker`")),
                "outcome: task without a marker must be rejected");
        assertTrue(guardIssues("        outcome: task\n" + "        marker: nope\n").stream()
                                                                                    .anyMatch(i -> i.contains("does not name a field")),
                "an unknown marker field must be rejected");
        assertTrue(guardIssues("        outcome: task\n" + "        marker: note\n").stream()
                                                                                    .anyMatch(i -> i.contains("must be a boolean field")),
                "a non-boolean marker must be rejected");
    }

    @Test
    void guardOutcomeRejectRequiresAStatusIdAndAnEntityStatusRelation() {
        // Order declares no EntityStatus relation, so reject has nowhere to write.
        assertTrue(guardIssues("        outcome: reject\n" + "        setStatus: 3\n").stream()
                                                                                      .anyMatch(i -> i.contains(
                                                                                              "requires a `function: EntityStatus` relation")),
                "reject without an EntityStatus relation must be rejected");
        assertTrue(guardIssues("        outcome: reject\n").stream()
                                                           .anyMatch(i -> i.contains("requires `setStatus`")),
                "reject without setStatus must be rejected");
    }

    @Test
    void guardRejectsAnUnknownOutcomeAndAMisplacedCompanionKey() {
        assertTrue(guardIssues("        outcome: whenever\n").stream()
                                                             .anyMatch(i -> i.contains("unknown `outcome`")),
                "an unknown outcome must be rejected");
        assertTrue(guardIssues("        marker: withinCredit\n").stream()
                                                                .anyMatch(i -> i.contains("marker` but its outcome is [block]")),
                "a marker on the default block outcome must be rejected");
        assertTrue(guardIssues("        outcome: task\n" + "        marker: withinCredit\n" + "        setStatus: 3\n").stream()
                                                                                                                       .anyMatch(
                                                                                                                               i -> i.contains(
                                                                                                                                       "setStatus` but its outcome is [task]")),
                "a setStatus on a task outcome must be rejected");
    }

    private static final String FIELD_PATTERN = """
            name: banking
            entities:
              - name: Account
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: iban, type: string, length: 34, pattern: '^[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}$' }
                  - { name: balance, type: decimal }
            """;

    /** A field's input-format regex (#6336). */
    @Test
    void fieldPatternParses() {
        IntentModel model = IntentParser.parse(FIELD_PATTERN);
        assertEquals("^[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}$", model.getEntities()
                                                               .get(0)
                                                               .getFields()
                                                               .get(1)
                                                               .getPattern());
    }

    @Test
    void fieldPatternIsRejectedOnANonStringField() {
        // On a numeric property widgetPattern is the DISPLAY format, so a regex there would corrupt it.
        String yaml =
                FIELD_PATTERN.replace("- { name: balance, type: decimal }", "- { name: balance, type: decimal, pattern: '^[0-9]+$' }");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("`pattern` applies to a string/text field")),
                "expected a type restriction issue, got: " + ex.getIssues());
    }

    @Test
    void fieldPatternIsRejectedWhenItIsNotAValidRegex() {
        String yaml = FIELD_PATTERN.replace("'^[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}$'", "'^[A-Z(unclosed'");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("`pattern` is not a valid regular expression")),
                "expected an invalid-regex issue, got: " + ex.getIssues());
    }

    private static final String FIELD_NORMALIZE = """
            name: crm
            entities:
              - name: Contact
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: phone, type: string, length: 20, normalize: [strip: " -()"], pattern: '^\\+[1-9][0-9]{6,14}$' }
                  - { name: iban, type: string, length: 34, normalize: [upper, strip: " ", trim] }
                  - { name: code, type: string, length: 10, normalize: lower }
                  - { name: age, type: integer }
                  - { name: vat, type: string, length: 20, unique: true, normalize: [emptyToNull, trim] }
            """;

    /** A field's {@code normalize:} (#7726): a list of transforms, or one bare transform. */
    @Test
    void fieldNormalizeParses() {
        List<FieldIntent> fields = IntentParser.parse(FIELD_NORMALIZE)
                                               .getEntities()
                                               .get(0)
                                               .getFields();
        FieldIntent phone = fields.get(1);
        assertFalse(phone.normalizeTrim());
        assertEquals(" -()", phone.normalizeStrip());
        assertNull(phone.normalizeCase());
        FieldIntent iban = fields.get(2);
        assertTrue(iban.normalizeTrim());
        assertEquals(" ", iban.normalizeStrip());
        assertEquals("upper", iban.normalizeCase());
        // The scalar shorthand is wrapped into a one-entry list.
        assertEquals("lower", fields.get(3)
                                    .normalizeCase());
        assertNull(fields.get(4)
                         .getNormalize());
        // emptyToNull (#8492) may be listed anywhere - it always runs last.
        assertTrue(fields.get(5)
                         .normalizeEmptyToNull());
        assertTrue(fields.get(5)
                         .normalizeTrim());
        assertFalse(iban.normalizeEmptyToNull());
    }

    @Test
    void fieldNormalizeRefusesWhatItCannotMean() {
        assertNormalizeIssue(FIELD_NORMALIZE.replace("- { name: age, type: integer }", "- { name: age, type: integer, normalize: [trim] }"),
                "`normalize` applies to a string/text field");
        assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: [lower, upper]"), "both `upper` and `lower`");
        assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: [trim, trim]"), "lists [trim] twice");
        assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: [strip]"), "`strip` without the characters");
        assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: [strip: \"\"]"), "needs the characters to remove");
        assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: [upper: yes]"), "takes no argument");
        assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: [capitalize]"),
                "unknown `normalize` transform [capitalize]");
        assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: []"), "declares an empty `normalize`");
        assertNormalizeIssue(FIELD_NORMALIZE.replace("unique: true, normalize: [emptyToNull", "required: true, normalize: [emptyToNull"),
                "lists `emptyToNull` on a required field");
        assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: [emptyToNull: yes]"), "takes no argument");
    }

    /**
     * {@code normalize: [phone: {default: "+359"}]} (#8920): the dial prefix a national number gets;
     * refused bare, unquoted (YAML reads {@code +359} as a number), off the {@code +<code>} shape, or
     * with any key besides {@code default}.
     */
    @Test
    void fieldNormalizePhoneTakesAQuotedDialPrefix() {
        String yaml =
                FIELD_NORMALIZE.replace("normalize: [strip: \" -()\"]", "normalize: [strip: \" -.()\", { phone: { default: \"+359\" } }]");
        FieldIntent phone = IntentParser.parse(yaml)
                                        .getEntities()
                                        .get(0)
                                        .getFields()
                                        .get(1);
        assertEquals("+359", phone.normalizePhone());
        assertEquals(" -.()", phone.normalizeStrip());
        assertNull(IntentParser.parse(FIELD_NORMALIZE)
                               .getEntities()
                               .get(0)
                               .getFields()
                               .get(1)
                               .normalizePhone());
        assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: [phone]"), "lists `phone` without the dial prefix");
        for (String phoneArgument : List.of("{ default: +359 }", "{ default: \"359\" }", "{ default: \"+0\" }",
                "{ prefixFrom: Country.dialCode, default: \"+359\" }", "\"+359\"")) {
            assertNormalizeIssue(FIELD_NORMALIZE.replace("normalize: lower", "normalize: [phone: " + phoneArgument + "]"),
                    "`phone` takes the dial prefix of a national number");
        }
    }

    private static void assertNormalizeIssue(String yaml, String expected) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains(expected)),
                "expected an issue containing [" + expected + "], got: " + ex.getIssues());
    }

    private static final String FIELD_FORMAT = """
            name: crm
            entities:
              - name: Contact
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 320, format: email }
                  - { name: age, type: integer }
            """;

    /** A field's named `format` (#6463) - a preset over `pattern`. */
    @Test
    void fieldFormatParses() {
        IntentModel model = IntentParser.parse(FIELD_FORMAT);
        assertEquals("email", model.getEntities()
                                   .get(0)
                                   .getFields()
                                   .get(1)
                                   .getFormat());
    }

    @Test
    void unknownFieldFormatIsRejected() {
        String yaml = FIELD_FORMAT.replace("format: email", "format: ssn");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("unknown `format` [ssn]")),
                "expected an unknown-format issue, got: " + ex.getIssues());
    }

    /** `format: iban` (#8302) is a named format of a string field, under the same rules as email. */
    @Test
    void fieldFormatIbanParses() {
        IntentModel model = IntentParser.parse(FIELD_FORMAT.replace("format: email", "format: iban"));
        assertEquals("iban", model.getEntities()
                                  .get(0)
                                  .getFields()
                                  .get(1)
                                  .getFormat());
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(
                FIELD_FORMAT.replace("- { name: age, type: integer }", "- { name: age, type: integer, format: iban }")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("`format` applies to a string field")),
                "expected a type restriction issue, got: " + ex.getIssues());
    }

    /** `format: url` (#9249) is a named format of a string field, under the same rules as email. */
    @Test
    void fieldFormatUrlParses() {
        IntentModel model = IntentParser.parse(FIELD_FORMAT.replace("format: email", "format: url"));
        assertEquals("url", model.getEntities()
                                 .get(0)
                                 .getFields()
                                 .get(1)
                                 .getFormat());
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(
                FIELD_FORMAT.replace("- { name: age, type: integer }", "- { name: age, type: integer, format: url }")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("`format` applies to a string field")),
                "expected a type restriction issue, got: " + ex.getIssues());
    }

    @Test
    void fieldFormatIsRejectedOnANonStringField() {
        String yaml = FIELD_FORMAT.replace("- { name: age, type: integer }", "- { name: age, type: integer, format: email }");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("`format` applies to a string field")),
                "expected a type restriction issue, got: " + ex.getIssues());
    }

    @Test
    void declaringBothFormatAndPatternIsRejected() {
        // Both land on widgetPattern, so which one wins would be invisible to the author.
        String yaml = FIELD_FORMAT.replace("format: email", "format: email, pattern: '^x$'");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("declares both `format` and `pattern`")),
                "expected a both-declared issue, got: " + ex.getIssues());
    }

    /**
     * A process with a parallel step (#6556), assembled by concatenation so each per-test {@code steps}
     * fragment keeps exact six-space indentation - a multi-line value interpolated into a text block is
     * not re-indented and breaks the YAML.
     */
    private static String parallelProcess(String steps) {
        return "name: pp\n" //
                + "entities:\n" //
                + "  - name: OrderStatus\n" //
                + "    function: Setting\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "      - { name: name, type: string }\n" //
                + "  - name: SalesOrder\n" //
                + "    fields:\n" //
                + "      - { name: id, type: integer, primaryKey: true, generated: true }\n" //
                + "    relations:\n" //
                + "      - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }\n" //
                + "processes:\n" //
                + "  - name: Review\n" //
                + "    trigger: { onCreate: SalesOrder }\n" //
                + "    steps:\n" //
                + steps //
                + "forms:\n" //
                + "  - { name: ReviewOrder, forEntity: SalesOrder, fields: [Status], actions: [approve] }\n";
    }

    private static final String P_FORK =
            "      - { name: reviews, kind: parallel, args: { branches: [techReview, commercialReview], next: consolidate } }\n";
    private static final String P_TECH = "      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder } }\n";
    private static final String P_COMMERCIAL =
            "      - { name: commercialReview, kind: userTask, args: { assignee: manager, form: ReviewOrder } }\n";
    private static final String P_CONSOLIDATE =
            "      - { name: consolidate, kind: serviceTask, args: { setRelationField: Status, value: 2 } }\n";

    @Test
    void parallelStepParses() {
        IntentParser.parse(parallelProcess(P_FORK + P_TECH + P_COMMERCIAL + P_CONSOLIDATE + "      - { name: done, kind: end }\n"));
    }

    @Test
    void parallelWithFewerThanTwoBranchesIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(
                        parallelProcess("      - { name: reviews, kind: parallel, args: { branches: [techReview], next: consolidate } }\n"
                                + P_TECH + P_CONSOLIDATE)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("needs a `branches` list of at least two")),
                "expected a too-few-branches issue, got: " + ex.getIssues());
    }

    @Test
    void parallelUnknownBranchIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(parallelProcess(
                        "      - { name: reviews, kind: parallel, args: { branches: [techReview, nope], next: consolidate } }\n" + P_TECH
                                + P_CONSOLIDATE)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("branch [nope] is not a declared step")),
                "expected an unknown-branch issue, got: " + ex.getIssues());
    }

    /** A branch that is a two-step chain, and a branch that is itself a nested fork (#6568). */
    @Test
    void parallelBranchChainsAndNestedForksParse() {
        IntentParser.parse(parallelProcess(
                P_FORK + "      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder, next: techSignoff } }\n"
                        + "      - { name: techSignoff, kind: serviceTask, args: { setRelationField: Status, value: 2 } }\n"
                        + "      - { name: commercialReview, kind: parallel, args: { branches: [pricing, legal] } }\n"
                        + "      - { name: pricing, kind: userTask, args: { assignee: manager, form: ReviewOrder } }\n"
                        + "      - { name: legal, kind: userTask, args: { assignee: manager, form: ReviewOrder } }\n" + P_CONSOLIDATE));
    }

    @Test
    void parallelBranchRoutingToTheForksOwnNextIsRejected() {
        // `consolidate` is what the JOIN flows into - a branch converges on `join`, never on it directly
        // (otherwise the branch and the join both feed it and the flow loops back into the branch).
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(parallelProcess(
                P_FORK + "      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder, next: consolidate } }\n"
                        + P_COMMERCIAL + P_CONSOLIDATE)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("next [consolidate] is also reachable from inside one of its branches")),
                "expected a converge-on-join issue, got: " + ex.getIssues());
    }

    @Test
    void parallelBranchRoutingToEndIsRejected() {
        // A token that ends inside a branch never reaches the join, and the instance hangs on it.
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(parallelProcess(
                        P_FORK + "      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder, next: end } }\n"
                                + P_COMMERCIAL + P_CONSOLIDATE)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("routes to `end` from inside a parallel branch")),
                "expected an end-inside-a-branch issue, got: " + ex.getIssues());
    }

    /** A reminder that ends at the join runs beside its task (#9882). */
    @Test
    void aTimeoutChainEndingAtTheJoinInsideABranchParses() {
        IntentParser.parse(parallelProcess(P_FORK
                + "      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder, timeout: { after: P2D, then: remind } } }\n"
                + "      - { name: remind, kind: serviceTask, args: { setRelationField: Status, value: 2 } }\n" + P_COMMERCIAL
                + P_CONSOLIDATE));
    }

    @Test
    void aTimeoutChainRoutingBackIntoItsBranchIsRejected() {
        // The timeout leaves the review waiting: a reminder that continues into the branch's own path
        // runs `techSignoff` twice and hands the join one token too many (#9882).
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(parallelProcess(P_FORK
                + "      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder, next: techSignoff, timeout: { after: P2D, then: remind } } }\n"
                + "      - { name: remind, kind: serviceTask, args: { setRelationField: Status, value: 2, next: techSignoff } }\n"
                + "      - { name: techSignoff, kind: serviceTask, args: { setRelationField: Status, value: 2 } }\n" + P_COMMERCIAL
                + P_CONSOLIDATE)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("step [remind] routes the chain of a `timeout` to [techSignoff]")),
                "expected a reminder-chain issue, got: " + ex.getIssues());
    }

    @Test
    void aTimeoutRoutedStraightIntoItsBranchsOwnPathIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(parallelProcess(P_FORK
                + "      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder, next: techSignoff, timeout: { after: P2D, then: techSignoff } } }\n"
                + "      - { name: techSignoff, kind: serviceTask, args: { setRelationField: Status, value: 2 } }\n" + P_COMMERCIAL
                + P_CONSOLIDATE)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("step [techReview] routes the chain of a `timeout` to [techSignoff]")),
                "expected a reminder-chain issue, got: " + ex.getIssues());
    }

    @Test
    void theJoinLiteralOutsideAParallelBranchIsRejected() {
        IntentValidationException ex =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(parallelProcess(P_FORK + P_TECH + P_COMMERCIAL
                        + "      - { name: consolidate, kind: serviceTask, args: { setRelationField: Status, value: 2, next: join } }\n")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("routes to `join`, which is only valid inside a parallel branch")),
                "expected a join-outside-a-branch issue, got: " + ex.getIssues());
    }

    @Test
    void aStepReachableFromTwoParallelBranchesIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(parallelProcess(P_FORK
                        + "      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder, next: sign } }\n"
                        + "      - { name: commercialReview, kind: userTask, args: { assignee: manager, form: ReviewOrder, next: sign } }\n"
                        + "      - { name: sign, kind: serviceTask, args: { setRelationField: Status, value: 2 } }\n" + P_CONSOLIDATE)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("step [sign] is reachable from more than one parallel branch")),
                "expected a shared-step issue, got: " + ex.getIssues());
    }

    @Test
    void routingIntoAParallelBranchFromTheMainFlowIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(parallelProcess(P_FORK
                + P_TECH + P_COMMERCIAL
                + "      - { name: consolidate, kind: serviceTask, args: { setRelationField: Status, value: 2, next: techReview } }\n")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("which is inside a parallel branch - a branch is entered through its fork only")),
                "expected a routes-into-a-branch issue, got: " + ex.getIssues());
    }

    @Test
    void parallelUnknownNextIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(parallelProcess(
                        "      - { name: reviews, kind: parallel, args: { branches: [techReview, commercialReview], next: nowhere } }\n"
                                + P_TECH + P_COMMERCIAL)));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("next [nowhere] is not a declared step or `end`")),
                "expected an unknown-next issue, got: " + ex.getIssues());
    }

    /**
     * `locksWithMaster: false` only means something on a composition child - a top-level entity has no
     * master whose lock it could outlive, so the declaration is rejected instead of silently ignored.
     */
    @Test
    void locksWithMasterIsRejectedOnAnEntityThatIsNotACompositionChild() {
        String yaml = """
                name: sales
                entities:
                  - name: Invoice
                    immutableWhen: "Status == 3"
                    locksWithMaster: false
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("not a composition child")),
                "a non-child locksWithMaster should be rejected, got: " + ex.getIssues());
    }

    /**
     * A master that never locks makes the declaration inert. That is the
     * authored-but-silently-unconsumed failure mode, so it fails at authoring time rather than in
     * production.
     */
    @Test
    void locksWithMasterIsRejectedWhenTheMasterNeverLocks() {
        String yaml = """
                name: sales
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: InvoiceAllocation
                    locksWithMaster: false
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("never locks")),
                "an inert locksWithMaster should be rejected, got: " + ex.getIssues());
    }

    /** The valid shape parses: a composition child of a master that does lock. */
    @Test
    void locksWithMasterParsesOnACompositionChildOfALockingMaster() {
        String yaml = """
                name: sales
                entities:
                  - name: Invoice
                    immutableWhen: "Status == 3"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: InvoiceAllocation
                    locksWithMaster: false
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                """;
        IntentModel model = IntentParser.parse(yaml);
        assertFalse(model.getEntities()
                         .stream()
                         .filter(e -> "InvoiceAllocation".equals(e.getName()))
                         .findFirst()
                         .orElseThrow()
                         .locksWithMaster());
    }

    /** An HR model whose Employee carries a role-scoped daily rate. */
    private static String visibleToYaml(String rateAttributes, String extraFields) {
        return """
                name: hr
                permissions:
                  - { role: Payroll }
                  - { role: Administrator }
                entities:
                  - name: Employee
                    identity: email
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: email, type: string, required: true, unique: true, length: 320 }
                      - { name: dailyRate, type: decimal%s }
                %s""".formatted(rateAttributes, extraFields);
    }

    @Test
    void visibleToScopesAFieldToTheRolesItLists() {
        IntentModel model = IntentParser.parse(visibleToYaml(", visibleTo: [Payroll, Administrator]", ""));

        assertEquals(List.of("Payroll", "Administrator"), model.getEntities()
                                                               .get(0)
                                                               .getFields()
                                                               .stream()
                                                               .filter(f -> "dailyRate".equals(f.getName()))
                                                               .findFirst()
                                                               .orElseThrow()
                                                               .getVisibleTo());
    }

    /**
     * A role no permission grants would leave the field invisible to everybody, with nothing anywhere
     * to say so - so the typo is refused, and the message names the roles the intent does declare.
     */
    @Test
    void visibleToMustNameADeclaredRole() {
        IntentValidationException ex =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(visibleToYaml(", visibleTo: [Payrol]", "")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("names role [Payrol]") && i.contains("Administrator, Payroll")),
                "expected an undeclared-role issue naming the declared roles, got: " + ex.getIssues());
    }

    /**
     * {@code additive: true} on a permission entry is a declared key (issue #8852), absent means false,
     * and a mis-spelled one is refused like any unknown key rather than silently replacing the
     * convention roles the author meant to keep.
     */
    @Test
    void aPermissionEntryMayBeAdditive() {
        String yaml = visibleToYaml("", "").replace("- { role: Payroll }", "- { role: Payroll, can: [Employee:read], additive: true }");
        IntentModel model = IntentParser.parse(yaml);

        assertTrue(model.getPermissions()
                        .get(0)
                        .isAdditive());
        assertFalse(model.getPermissions()
                         .get(1)
                         .isAdditive());
        IntentValidationException ex =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml.replace("additive: true", "aditive: true")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("aditive")),
                "expected an unknown-key issue, got: " + ex.getIssues());
    }

    /**
     * {@code additive} keeps the convention roles of the resources an entry names and {@code exclusive}
     * gates them by the authored roles only, so one entry cannot say both.
     */
    @Test
    void aPermissionEntryCannotBeBothAdditiveAndExclusive() {
        String yaml = visibleToYaml("", "").replace("- { role: Payroll }",
                "- { role: Payroll, can: [Employee:read], additive: true, exclusive: true }");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("permission [Payroll] declares both additive and exclusive")),
                "expected the additive/exclusive refusal, got: " + ex.getIssues());
        // Either one alone, and the two on separate entries of the role, parse.
        IntentParser.parse(yaml.replace(", exclusive: true", ""));
        IntentParser.parse(yaml.replace("additive: true, ", ""));
        IntentParser.parse(yaml.replace(", exclusive: true }", " }\n  - { role: Payroll, can: [Employee:write], exclusive: true }"));
    }

    /**
     * An empty allow-list parses identically to an absent one, so it is refused rather than ignored.
     */
    @Test
    void anEmptyVisibleToIsRefused() {
        IntentValidationException ex =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(visibleToYaml(", visibleTo: []", "")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("empty `visibleTo`")),
                "expected an empty-allow-list issue, got: " + ex.getIssues());
    }

    @Test
    void visibleToIsRefusedOnTheFieldsTheSurfacesNeed() {
        String key = visibleToYaml("", "").replace("primaryKey: true, generated: true }",
                "primaryKey: true, generated: true," + " visibleTo: [Payroll] }");
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(key));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("not allowed on the primary key")),
                "expected a primary-key issue, got: " + ex.getIssues());

        String identity = visibleToYaml("", "").replace("unique: true, length: 320 }", "unique: true, length: 320, visibleTo: [Payroll] }");
        IntentValidationException ex2 = assertThrows(IntentValidationException.class, () -> IntentParser.parse(identity));
        assertTrue(ex2.getIssues()
                      .stream()
                      .anyMatch(i -> i.contains("not allowed on the identity field")),
                "expected an identity-field issue, got: " + ex2.getIssues());
    }

    /** The generated {@code Name} is a plain column, so a restricted field must not compose one. */
    @Test
    void visibleToMustNotLeakThroughALabel() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(visibleToYaml(", visibleTo: [Payroll]", "    label: \"{dailyRate}\"\n")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("restricted by visibleTo")),
                "expected a restricted-token issue, got: " + ex.getIssues());
    }

    /**
     * A total summed from a restricted field is that same figure on another entity, where nothing would
     * scope it - so the derived field inherits the allow-list of its source.
     */
    @Test
    void aTotalOverARestrictedFieldInheritsItsAllowList() {
        String yaml = """
                name: hr
                permissions:
                  - { role: Payroll }
                entities:
                  - name: Payslip
                    function: Document
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal, aggregate: true }
                  - name: PayslipItem
                    function: DocumentItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal, visibleTo: [Payroll] }
                    relations:
                      - { name: Payslip, kind: manyToOne, to: Payslip, composition: true, required: true }
                """;
        IntentModel model = IntentParser.parse(yaml);

        assertEquals(List.of("Payroll"), model.getEntities()
                                              .stream()
                                              .filter(e -> "Payslip".equals(e.getName()))
                                              .findFirst()
                                              .orElseThrow()
                                              .getFields()
                                              .stream()
                                              .filter(f -> "total".equals(f.getName()))
                                              .findFirst()
                                              .orElseThrow()
                                              .getVisibleTo(),
                "the document total is the sum of a restricted line figure and must be scoped the same way");
    }

    @Test
    // A register through a source that references the entity twice has no defensible default, so the
    // parser asks which relation to list through rather than picking one; naming it resolves it.
    void relatedRequiresViaWhenTheSourceReferencesTheEntityMoreThanOnce() {
        String ambiguous = """
                name: billing
                entities:
                  - name: Company
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    related:
                      - { entity: Invoice }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: issuer, kind: manyToOne, to: Company }
                      - { name: recipient, kind: manyToOne, to: Company }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(ambiguous));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("via:")),
                "an ambiguous register must ask for via:, got: " + ex.getIssues());

        IntentModel model = IntentParser.parse(ambiguous.replace("{ entity: Invoice }", "{ entity: Invoice, via: issuer }"));
        assertEquals("issuer", model.getEntities()
                                    .get(0)
                                    .getRelated()
                                    .get(0)
                                    .getVia());
    }

    @Test
    // A register's source must actually reference the entity, its show: names must be its own, and a
    // composition child is refused: it is already edited in place as a detail / items collection.
    void relatedRejectsAnUnrelatedSourceAnUnknownColumnAndACompositionChild() {
        String yaml = """
                name: library
                entities:
                  - name: Member
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    related:
                      - entity: Book
                      - entity: Loan
                        show: [borrowedOn]
                  - name: Book
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Loan
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: loanedOn, type: date }
                    relations:
                      - { name: member, kind: manyToOne, to: Member, composition: true, required: true }
                """;
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("[Book]") && i.contains("nothing to list")),
                "a source that does not reference the entity must be reported, got: " + ex.getIssues());
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("borrowedOn")),
                "a show: name that is not a property of the source must be reported, got: " + ex.getIssues());
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("composition child")),
                "a composition child is already an editable collection, got: " + ex.getIssues());
    }

    /**
     * A customer listing its support tickets, the {@code show:} and the ticket's audit flag filled in
     * per test.
     */
    private static final String RELATED_AUDIT = """
            name: support
            entities:
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                related:
                  - entity: SupportTicket
                    show: %s
              - name: SupportTicket
                audit: %s
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer, required: true }
            """;

    /**
     * When and by whom a referencing record was opened is what a register is most often read for, and
     * an {@code audit: true} source carries exactly that (#8062) - matched case-insensitively, like
     * every other {@code show:} name.
     */
    @Test
    void anAuditSourcesCreatedAtAndCreatedByMayBeShown() {
        IntentModel model =
                IntentParser.parse(RELATED_AUDIT.formatted("[id, subject, CreatedAt, createdBy, UpdatedAt, UpdatedBy]", "true"));
        assertEquals(List.of("id", "subject", "CreatedAt", "createdBy", "UpdatedAt", "UpdatedBy"), model.getEntities()
                                                                                                        .get(0)
                                                                                                        .getRelated()
                                                                                                        .get(0)
                                                                                                        .getShow());
    }

    /**
     * A source without {@code audit: true} has no audit columns, and the refusal says which flag is
     * missing.
     */
    @Test
    void anAuditColumnOfANonAuditSourceIsRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(RELATED_AUDIT.formatted("[subject, CreatedAt]", "false")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains("[CreatedAt] is an audit column, and [SupportTicket] is not audit: true")),
                "an audit column of a non-audit source must name the flag, got: " + ex.getIssues());
    }

    /** The audit columns widen what an audit source may show by exactly those four names. */
    @Test
    void anUnknownShowEntryIsStillRejected() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(RELATED_AUDIT.formatted("[CreatedAt, OpenedAt]", "true")));
        assertEquals(1, ex.getIssues()
                          .size(),
                "only the unknown name may be reported, got: " + ex.getIssues());
        assertTrue(ex.getIssues()
                     .get(0)
                     .contains("show references [OpenedAt] which is not a field or relation of [SupportTicket]"),
                ex.getIssues()
                  .get(0));
    }

    /**
     * A header value required when ANY line satisfies a condition (#7560) - the legal ground a
     * zero-rated line calls for (ЗДДС чл. 114). Read where the lines are, so it needs the gate.
     */
    @Test
    void aHeaderValueMayBeRequiredWhenAnyLineMatches() {
        String yaml = """
                name: billing
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: ISSUED }
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Invoice
                    checks:
                      - { kind: requiredWhen, field: vatGround, whenAnyItem: "vatRate == 0", status: ISSUED,
                          message: "A zero-rated line needs its legal ground (VAT Act art. 114)" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: vatGround, type: string, length: 200 }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: DRAFT }
                      - { name: lines, kind: oneToMany, to: InvoiceLine }
                  - name: InvoiceLine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: vatRate, type: decimal }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                """;
        IntentModel model = IntentParser.parse(yaml);
        assertEquals(2, model.getEntities()
                             .get(1)
                             .getChecks()
                             .get(0)
                             .getStatus(),
                "the gate resolves the seeded name to its id");

        java.util.function.Function<String, String> refusalOf =
                broken -> assertThrows(IntentValidationException.class, () -> IntentParser.parse(broken)).getMessage();
        // The lines are read where the document is persisted carrying its status, never on every write.
        assertTrue(refusalOf.apply(yaml.replace(", status: ISSUED", ""))
                            .contains("whenAnyItem requires a `status` gate"));
        // A line condition reads the line itself.
        assertTrue(refusalOf.apply(yaml.replace("vatRate == 0", "Invoice.vatGround == 'x'"))
                            .contains("walks a relation"));
        assertTrue(refusalOf.apply(yaml.replace("vatRate == 0", "vatRatio == 0"))
                            .contains("is not a field or to-one relation of the items entity [InvoiceLine]"));
        assertTrue(refusalOf.apply(yaml.replace("vatRate == 0", "vatRate == 'zero'"))
                            .contains("which is not a value of that type"));
        // Nothing to read the lines of.
        assertTrue(refusalOf.apply(yaml.replace("composition: true, ", ""))
                            .contains("requires the entity to own a composition child"));
    }

    /**
     * {@code defaultValue: now} (#7603) is the current moment in the field's own shape, so it parses on
     * the four fields that hold one and is refused on any other - where it would be stored as the text
     * "now", or fail as a number - with the same wording the duplicable rule uses.
     */
    @Test
    void defaultValueNowIsOnlyAMomentFieldsDefault() {
        String ok = """
                name: billing
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id,         type: integer, primaryKey: true, generated: true }
                      - { name: date,       type: date, required: true, defaultValue: now }
                      - { name: recordedAt, type: timestamp, defaultValue: now }
                      - { name: period,     type: month, defaultValue: now }
                      - { name: week,       type: week, defaultValue: now }
                """;
        IntentModel model = IntentParser.parse(ok);
        assertEquals("now", model.getEntities()
                                 .get(0)
                                 .getFields()
                                 .get(1)
                                 .getDefaultValue());

        String bad = """
                name: billing
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: note,  type: string, defaultValue: now }
                      - { name: total, type: decimal, defaultValue: now }
                """;
        List<String> issues = assertThrows(IntentValidationException.class, () -> IntentParser.parse(bad)).getIssues();
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("field [note] declares defaultValue: now, but a [string] field does not hold a moment")),
                "expected the string field refused, got: " + issues);
        assertTrue(issues.stream()
                         .anyMatch(i -> i.contains("field [total] declares defaultValue: now")),
                "expected the decimal field refused, got: " + issues);
    }

    /**
     * {@code orderBy:} (#7727) takes a bare property name, the full {@code { field, dir }} form and a
     * single property without the list; every name must resolve, no name may repeat, and a direction
     * other than asc/desc is a typo rather than a default worth guessing at.
     */
    @Test
    void orderByParsesItsThreeShapesAndRefusesWhatCannotOrderAnything() {
        String yaml = """
                name: sales
                entities:
                  - name: Account
                    orderBy: number
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                  - name: Entry
                    orderBy: [{ field: date, dir: DESC }, number, account]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: date, type: date }
                    relations:
                      - { name: account, kind: manyToOne, to: Account }
                """;
        IntentModel model = IntentParser.parse(yaml);
        assertEquals(List.of("number"), model.getEntities()
                                             .get(0)
                                             .getOrderBy()
                                             .stream()
                                             .map(OrderByIntent::getField)
                                             .toList(),
                "a single property needs no list");
        List<OrderByIntent> entry = model.getEntities()
                                         .get(1)
                                         .getOrderBy();
        assertEquals(List.of("date", "number", "account"), entry.stream()
                                                                .map(OrderByIntent::getField)
                                                                .toList());
        assertEquals("desc", entry.get(0)
                                  .direction(),
                "the direction is case-insensitive");
        assertEquals("asc", entry.get(1)
                                 .direction(),
                "a term without one is ascending");

        assertTrue(issuesOf("""
                name: sales
                entities:
                  - name: Account
                    orderBy: [code]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                """).stream()
                    .anyMatch(i -> i.contains("orderBy references [code]")),
                "a name the entity does not declare orders nothing");
        assertTrue(issuesOf("""
                name: sales
                entities:
                  - name: Account
                    orderBy: [number, number]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                """).stream()
                    .anyMatch(i -> i.contains("more than once")),
                "a repeated term can never break a tie the first one did not");
        assertTrue(issuesOf("""
                name: sales
                entities:
                  - name: Account
                    orderBy: [{ field: number, dir: descending }]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                """).stream()
                    .anyMatch(i -> i.contains("it is asc or desc")));
    }

    private static List<String> issuesOf(String yaml) {
        return assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml)).getIssues();
    }
}
