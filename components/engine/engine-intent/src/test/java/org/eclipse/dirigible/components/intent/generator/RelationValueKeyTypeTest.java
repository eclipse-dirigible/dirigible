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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.edm.EdmIntentGenerator;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.repository.local.LocalRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.Gson;

/**
 * A constant an intent gives to a relation is typed as the key of the relation's target (#9827), a
 * target of this model and one of another model alike. Over an integer key every descriptor and
 * stub is what it was before the type was read.
 */
class RelationValueKeyTypeTest {

    private static final String WORKSPACE = "/users/admin/workspace/";

    /** The model owning the target {@code Carrier} and a create-from's target {@code Booking}. */
    private static final String CARRIERS = """
            name: carriers
            entities:
              - name: Carrier
                fields:
                  - { name: id, type: KEY, primaryKey: true, generated: true }
              - name: Booking
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: carrier, kind: manyToOne, to: Carrier }
              - name: BookingItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Booking, kind: manyToOne, to: Booking, composition: true }
                  - { name: carrier, kind: manyToOne, to: Carrier }
            """;

    private static final String PARCELS = """
            name: parcels
            uses:
              - { model: carriers, project: carriers }
            entities:
              - name: Depot
                fields:
                  - { name: id, type: KEY, primaryKey: true, generated: true }
              - name: Parcel
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
              - name: ParcelItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Parcel, kind: manyToOne, to: Parcel, composition: true }
              - name: Pickup
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Parcel,  kind: manyToOne, to: Parcel }
                  - { name: depot,   kind: manyToOne, to: Depot, calculatedActionOnCreate: custom.PickupDepot }
                  - { name: carrier, kind: manyToOne, to: Carrier, model: carriers, calculatedActionOnUpdate: custom.PickupCarrier }
              - name: PickupItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Pickup,  kind: manyToOne, to: Pickup, composition: true }
                  - { name: depot,   kind: manyToOne, to: Depot }
                  - { name: carrier, kind: manyToOne, to: Carrier, model: carriers }
            generates:
              - name: RequestPickup
                from: Parcel
                to: Pickup
                map: { Parcel: id }
                defaults: { depot: 5, carrier: 5 }
                items: { from: ParcelItem, to: PickupItem, defaults: { depot: 5, carrier: 5, amount: 5 } }
              - name: BookCarrier
                from: Parcel
                to: Booking
                uses: carriers
                defaults: { carrier: 5 }
                items: { from: ParcelItem, to: BookingItem, defaults: { carrier: 5, amount: 5 } }
            schedules:
              - name: pickups
                cron: "0 0 4 1 1 *"
                entity: Parcel
                generate:
                  to: Pickup
                  map: { Parcel: id }
                  defaults: { depot: 5, carrier: 5 }
                  children:
                    - to: PickupItem
                      parent: Pickup
                      forEach: { entity: ParcelItem, match: { Parcel: id } }
                      defaults: { depot: 5, carrier: 5, amount: 5 }
            posts:
              - name: parcelPickup
                forEntity: Parcel
                event: create
                into: Pickup
                idempotentBy: Parcel
                set: { depot: 5, carrier: 5 }
            postings:
              - name: parcelPosting
                event: { onCreate: Parcel }
                creates: Pickup
                backReference: Parcel
                map: { depot: 5, carrier: 5 }
                items:
                  - { amount: "1" }
            """;

    @TempDir
    private Path root;

    @Test
    void aLongKeyIsGivenALong() {
        LocalRepository repository = generate("long");
        Map<String, String> typed = Map.of("kind", "number", "text", "5", "type", "long");

        assertReadings(repository, typed, typed);
        assertStub(repository, "Long");
    }

    @Test
    void anIntegerKeyIsGivenWhatItWas() {
        LocalRepository repository = generate("integer");

        assertReadings(repository, Map.of("kind", "number", "text", "5"), Map.of("kind", "number", "text", "5", "type", "integer"));
        assertStub(repository, "Integer");
    }

    private static void assertReadings(LocalRepository repository, Map<String, String> written, Map<String, String> posted) {
        Map<?, ?> glue = new Gson().fromJson(read(repository, "parcels/parcels.glue"), Map.class);
        // the header and the items of each create-from, the schedule's record and its child, the posting
        // and its
        // update twin
        Map<String, Integer> depots = Map.of("generates", 2, "schedules", 2, "postings", 2, "posts", 1);
        Map<String, Integer> carriers = Map.of("generates", 4, "schedules", 2, "postings", 2, "posts", 1);
        for (String collection : depots.keySet()) {
            Map<String, String> expected = "posts".equals(collection) ? posted : written;
            assertEquals(Collections.nCopies(depots.get(collection), expected), readings(glue.get(collection), "Depot"), collection);
            assertEquals(Collections.nCopies(carriers.get(collection), expected), readings(glue.get(collection), "Carrier"), collection);
        }
        // a decimal column of the same rows keeps its own type
        Map<String, String> decimal = Map.of("kind", "number", "text", "5", "type", "decimal");
        assertEquals(List.of(decimal, decimal), readings(glue.get("generates"), "Amount"));
    }

    private static void assertStub(LocalRepository repository, String type) {
        for (String action : List.of("PickupDepot", "PickupCarrier")) {
            String stub = read(repository, "parcels/custom/" + action + ".java");
            assertTrue(stub.contains("implements CalculatedField<Object, " + type + ">"), stub);
            assertTrue(stub.contains("public " + type + " calculate(Object entity)"), stub);
        }
    }

    /** The readings assigned to a property, wherever in the descriptors, in their order. */
    private static List<Map<?, ?>> readings(Object node, String property) {
        List<Map<?, ?>> found = new ArrayList<>();
        if (node instanceof Map<?, ?> map) {
            if ((property.equals(map.get("targetProp")) || property.equals(map.get("field")))
                    && map.get("reading") instanceof Map<?, ?> reading) {
                found.add(reading);
            }
            map.values()
               .forEach(value -> found.addAll(readings(value, property)));
        } else if (node instanceof List<?> list) {
            list.forEach(value -> found.addAll(readings(value, property)));
        }
        return found;
    }

    private LocalRepository generate(String keyType) {
        LocalRepository repository = new LocalRepository(root.toString(), true);
        new EdmIntentGenerator().generate(context(CARRIERS, "carriers", keyType, repository));
        IntentGenerationContext parcels = context(PARCELS, "parcels", keyType, repository);
        new GlueIntentGenerator().generate(parcels);
        new CalculatedActionStubGenerator().generate(parcels);
        return repository;
    }

    private static IntentGenerationContext context(String yaml, String project, String keyType, LocalRepository repository) {
        IntentModel model = IntentParser.parse(yaml.replace("KEY", keyType));
        IntentGenerationContext context = TestContexts.context(model, repository, WORKSPACE + project, project);
        context.setSettings(IntentSettings.scaffold(model));
        return context;
    }

    private static String read(LocalRepository repository, String path) {
        return new String(repository.getResource(WORKSPACE + path)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }
}
