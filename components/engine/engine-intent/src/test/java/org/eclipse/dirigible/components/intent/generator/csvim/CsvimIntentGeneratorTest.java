/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.csvim;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * Verifies the CSV body rendering, in particular that a seed row may set a to-one relation's FK by
 * the relation's authored name ({@code Country: 34} on a City row) - the FK column is emitted with
 * the same {@code <ENTITY>_<RELATION>} dataName the EDM generator gives the FK property, and only
 * when a row actually references the relation (relation-free seeds keep their previous shape).
 */
class CsvimIntentGeneratorTest {

    private static final String YAML = """
            name: countries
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
                  - { name: Country, kind: manyToOne, to: Country, required: true }
            seeds:
              - name: cities
                entity: City
                rows:
                  - { id: 1, name: Sofia, Country: 34 }
                  - { id: 2, name: Rome,  Country: 110 }
              - name: countries
                entity: Country
                rows:
                  - { id: 34, name: Bulgaria }
            """;

    @Test
    void seedRowsMaySetAToOneRelationForeignKey() {
        IntentModel model = IntentParser.parse(YAML);
        String csv = CsvimIntentGenerator.renderCsvForTest(model.getEntities()
                                                                .get(1),
                model.getSeeds()
                     .get(0));
        assertEquals("""
                CITY_ID,CITY_NAME,CITY_COUNTRY
                1,Sofia,34
                2,Rome,110
                """, csv, "a row's relation-name key should become the FK column");
    }

    /**
     * A seed row may set a {@code subset} relation's value by its authored name - the literal
     * comma-separated key list. The cell carries the field delimiter, so it must be quoted (CSVIM's
     * enclosing-quote parsing handles it). A seed omitting the relation emits no column.
     */
    @Test
    void seedRowsMaySetASubsetValueAsAQuotedKeyList() {
        IntentModel model = IntentParser.parse("""
                name: schedules
                entities:
                  - name: PayerType
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Schedule
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: title, type: string }
                    relations:
                      - { name: payerTypes, kind: subset, to: PayerType }
                seeds:
                  - name: schedules
                    entity: Schedule
                    rows:
                      - { id: 1, title: Morning, payerTypes: "1,3" }
                      - { id: 2, title: Evening }
                """);
        String csv = CsvimIntentGenerator.renderCsvForTest(model.getEntities()
                                                                .get(1),
                model.getSeeds()
                     .get(0));
        assertEquals("""
                SCHEDULE_ID,SCHEDULE_TITLE,SCHEDULE_PAYER_TYPES
                1,Morning,"1,3"
                2,Evening,
                """, csv, "the subset value column rides the same <ENTITY>_<RELATION> formula, quoted because of the delimiter");
    }

    /**
     * The subset value's shape is normative - the selected keys ASCENDING and DE-DUPLICATED, an empty
     * selection null - and a seed is the one write that reaches the table through neither the generated
     * form nor the repository (CSVIM inserts straight into the database). So the CSV is where a seed's
     * shape is settled; authored out of order, it used to plant the one non-canonical row in the
     * column, which the first save of that record then silently rewrote (dirigible #6897).
     */
    @Test
    void aSubsetSeedValueIsWrittenInItsNormativeShape() {
        IntentModel model = IntentParser.parse("""
                name: schedules
                entities:
                  - name: PayerType
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Schedule
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: title, type: string }
                    relations:
                      - { name: payerTypes, kind: subset, to: PayerType }
                seeds:
                  - name: schedules
                    entity: Schedule
                    rows:
                      - { id: 1, title: Morning, payerTypes: "3,1" }
                      - { id: 2, title: Evening, payerTypes: "2,2" }
                      - { id: 3, title: Night }
                """);
        String csv = CsvimIntentGenerator.renderCsvForTest(model.getEntities()
                                                                .get(1),
                model.getSeeds()
                     .get(0));
        assertEquals("""
                SCHEDULE_ID,SCHEDULE_TITLE,SCHEDULE_PAYER_TYPES
                1,Morning,"1,3"
                2,Evening,2
                3,Night,
                """, csv, "a seed's subset value must be emitted ascending, de-duplicated, and empty when nothing is selected");
    }

    /**
     * A status row's {@code stage:} marker classifies the lifecycle (dirigible #6645); it is metadata,
     * not data, so it must never reach the imported table as a column.
     */
    @Test
    void theLifecycleStageMarkerIsNotACsvColumn() {
        IntentModel model = IntentParser.parse("""
                name: billing
                entities:
                  - name: InvoiceStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT, stage: draft }
                      - { id: 3, name: ISSUED, stage: live }
                """);
        assertEquals("""
                INVOICE_STATUS_ID,INVOICE_STATUS_NAME
                1,DRAFT
                3,ISSUED
                """, CsvimIntentGenerator.renderCsvForTest(model.getEntities()
                                                                .get(0),
                model.getSeeds()
                     .get(0)));
    }

    @Test
    void theBadgeVariantMarkerIsNotACsvColumn() {
        IntentModel model = IntentParser.parse("""
                name: shipping
                entities:
                  - name: ShipmentStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Shipment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: ShipmentStatus, function: EntityStatus, init: 1 }
                seeds:
                  - name: shipment-statuses
                    entity: ShipmentStatus
                    rows:
                      - { id: 1, name: BOOKED, stage: draft }
                      - { id: 2, name: IN_TRANSIT, variant: info }
                      - { id: 3, name: DELIVERED, stage: live, variant: success }
                """);
        assertEquals("""
                SHIPMENT_STATUS_ID,SHIPMENT_STATUS_NAME
                1,BOOKED
                2,IN_TRANSIT
                3,DELIVERED
                """, CsvimIntentGenerator.renderCsvForTest(model.getEntities()
                                                                .get(0),
                model.getSeeds()
                     .get(0)));
    }

    private static final String MULTILINGUAL_YAML = """
            name: uoms
            languages: [en, bg]
            entities:
              - name: UoM
                kind: setting
                multilingual: true
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
                  - { name: iso, type: string, length: 10 }
                  - { name: numerator, type: decimal }
            seeds:
              - name: uoms-bg
                entity: UoM
                language: bg
                rows:
                  - { id: 1, name: "Килограм" }
                  - { id: 2, name: "Литър", iso: "Л" }
            """;

    @Test
    void languageSeedRendersTheLangTableShape() {
        IntentModel model = IntentParser.parse(MULTILINGUAL_YAML);
        String csv = CsvimIntentGenerator.renderCsvForTest(model.getEntities()
                                                                .get(0),
                model.getSeeds()
                     .get(0));
        assertEquals("""
                Id,Name,Iso,Language
                1,Килограм,,bg
                2,Литър,Л,bg
                """, csv,
                "a language seed should render Id + the referenced translatable columns + the Language code, and leave GUID to the database (#9595)");
    }

    @Test
    void relationFreeSeedsKeepTheirShape() {
        IntentModel model = IntentParser.parse(YAML);
        String csv = CsvimIntentGenerator.renderCsvForTest(model.getEntities()
                                                                .get(0),
                model.getSeeds()
                     .get(1));
        assertEquals("""
                COUNTRY_ID,COUNTRY_NAME
                34,Bulgaria
                """, csv, "a seed that never references a relation must not gain FK columns");
    }

}
