/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.path.json.JsonPath;

/**
 * A value an intent gives to a relation is written as the key of its target, whatever the key's
 * type (#9827).
 *
 * <p>
 * Every place an intent writes a constant into a relation is authored three times: over a target of
 * this model with a {@code long} key, over one of another model, and over one with an integer key.
 * The application is generated, compiled and run, and the keys are read back. The long keys are
 * beyond the range of an int, so a key cut to one is seen as well.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRelationValueLongKeyIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    /** Owns the target of another model. Its project name differs from the model alias on purpose. */
    private static final String CARRIERS_PROJECT = "relation-value-carriers";
    private static final String PROJECT = "relationvalues";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/";
    private static final String CARRIERS_API = "/services/java/" + CARRIERS_PROJECT + "/gen/carriers/api/";
    private static final String EVENTS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/";
    private static final long TIMEOUT_SECONDS = 90;

    /** The keys the intents below name. */
    private static final long DEPOT = 3_000_000_001L;
    private static final long CARRIER = 3_000_000_002L;
    private static final int ZONE = 7;

    private static final String CARRIERS_YAML = """
            name: carriers
            description: who carries a parcel

            entities:
              - name: Carrier
                fields:
                  - { name: id,   type: long, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Zone
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Booking
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: carrier, kind: manyToOne, to: Carrier }
                  - { name: zone,    kind: manyToOne, to: Zone }
              - name: BookingItem
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: Booking, kind: manyToOne, to: Booking, composition: true, required: true }
                  - { name: carrier, kind: manyToOne, to: Carrier }
                  - { name: zone,    kind: manyToOne, to: Zone }

            seeds:
              - name: carriers
                entity: Carrier
                rows:
                  - { id: 3000000002, name: Post }
              - name: carrier-zones
                entity: Zone
                rows:
                  - { id: 7, name: Inner }
            """;

    private static final String YAML = """
            name: relationvalues
            description: constants an intent writes into relations

            uses:
              - { model: carriers, project: relation-value-carriers }

            entities:
              - name: Depot
                fields:
                  - { name: id,   type: long, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Zone
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Parcel
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
              - name: ParcelItem
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: Parcel, kind: manyToOne, to: Parcel, composition: true, required: true }

              # defaults: of a create-from, on the target and on its items
              - name: Pickup
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: depot,   kind: manyToOne, to: Depot }
                  - { name: carrier, kind: manyToOne, to: Carrier, model: carriers }
                  - { name: zone,    kind: manyToOne, to: Zone }
              - name: PickupItem
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: Pickup,  kind: manyToOne, to: Pickup, composition: true, required: true }
                  - { name: depot,   kind: manyToOne, to: Depot }
                  - { name: carrier, kind: manyToOne, to: Carrier, model: carriers }
                  - { name: zone,    kind: manyToOne, to: Zone }

              # set: of a post
              - name: Movement
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Parcel,  kind: manyToOne, to: Parcel }
                  - { name: depot,   kind: manyToOne, to: Depot }
                  - { name: carrier, kind: manyToOne, to: Carrier, model: carriers }
                  - { name: zone,    kind: manyToOne, to: Zone }

              # map: of a posting
              - name: Entry
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Parcel,  kind: manyToOne, to: Parcel }
                  - { name: depot,   kind: manyToOne, to: Depot }
                  - { name: carrier, kind: manyToOne, to: Carrier, model: carriers }
                  - { name: zone,    kind: manyToOne, to: Zone }
              - name: EntryLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Entry, kind: manyToOne, to: Entry, composition: true, required: true }

              # the calculated action of a relation
              - name: Tag
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: depot,   kind: manyToOne, to: Depot, calculatedActionOnCreate: custom.TagDepot }
                  - { name: carrier, kind: manyToOne, to: Carrier, model: carriers, calculatedActionOnCreate: custom.TagCarrier }
                  - { name: zone,    kind: manyToOne, to: Zone, calculatedActionOnCreate: custom.TagZone }

              # init: of a relation, and the setter of a process
              - name: Errand
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: depot,  kind: manyToOne, to: Depot, init: 3000000001 }
                  - { name: backup, kind: manyToOne, to: Depot }

            generates:
              - name: RequestPickup
                from: Parcel
                to: Pickup
                map: { title: title }
                defaults: { depot: 3000000001, carrier: 3000000002, zone: 7 }
                items:
                  from: ParcelItem
                  to: PickupItem
                  map: { title: title }
                  defaults: { depot: 3000000001, carrier: 3000000002, zone: 7 }
              - name: BookCarrier
                from: Parcel
                to: Booking
                uses: carriers
                map: { title: title }
                defaults: { carrier: 3000000002, zone: 7 }
                items:
                  from: ParcelItem
                  to: BookingItem
                  map: { title: title }
                  defaults: { carrier: 3000000002, zone: 7 }

            # never fires here: it is compiled
            schedules:
              - name: yearly-pickups
                cron: "0 0 4 1 1 *"
                entity: Parcel
                generate:
                  to: Pickup
                  map: { title: title }
                  defaults: { depot: 5, carrier: 5, zone: 7 }
                  children:
                    - to: PickupItem
                      parent: Pickup
                      forEach: { entity: ParcelItem, match: { Parcel: id } }
                      map: { title: title }
                      defaults: { depot: 5, carrier: 5, zone: 7 }

            posts:
              - name: parcelMovement
                forEntity: Parcel
                event: create
                into: Movement
                idempotentBy: Parcel
                set: { depot: 3000000001, carrier: 3000000002, zone: 7 }

            postings:
              - name: parcelEntry
                event: { onCreate: Parcel }
                creates: Entry
                backReference: Parcel
                map: { depot: 3000000001, carrier: 3000000002, zone: 7 }
                items:
                  - { amount: "1" }

            processes:
              - name: ErrandBackup
                trigger: { onCreate: Errand }
                steps:
                  - { name: assign, kind: serviceTask, args: { setRelationField: backup, value: 5, next: done } }
                  - { name: done, kind: end }

            seeds:
              - name: depots
                entity: Depot
                rows:
                  - { id: 5, name: South }
                  - { id: 3000000001, name: North }
              - name: zones
                entity: Zone
                rows:
                  - { id: 7, name: Inner }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_value_given_to_a_relation_is_the_key_of_its_target() {
        generate(CARRIERS_PROJECT, CARRIERS_YAML);
        generate(PROJECT, YAML);
        // the scaffolded actions as the developer finishes them: only the value is written
        implementAction("custom/TagDepot.java", DEPOT + "L");
        implementAction("custom/TagCarrier.java", CARRIER + "L");
        implementAction("custom/TagZone.java", String.valueOf(ZONE));
        publish(CARRIERS_PROJECT);
        publish(PROJECT);
        // a pass that met a half-copied publish leaves its problems until the next one; a class that really
        // does not compile stays in the list however many passes run
        restAssuredExecutor.execute(() -> {
            synchronizationProcessor.forceProcessSynchronizers();
            given().when()
                   .get("/services/ide/problems")
                   .then()
                   .statusCode(200)
                   .body("findAll { it.location.startsWith('/" + PROJECT + "/') }", empty());
        }, TIMEOUT_SECONDS);

        int parcel = create(API + "parcel/ParcelController", "{\"Title\":\"Books\"}");
        create(API + "parcel/ParcelItemController", "{\"Title\":\"Atlas\",\"Parcel\":" + parcel + "}");

        int pickup = run("RequestPickupGenerate", parcel);
        assertKeys(API + "pickup/PickupController", "Id", pickup, true);
        assertKeys(API + "pickup/PickupItemController", "Pickup", pickup, true);
        int booking = run("BookCarrierGenerate", parcel);
        assertKeys(CARRIERS_API + "booking/BookingController", "Id", booking, false);
        assertKeys(CARRIERS_API + "booking/BookingItemController", "Booking", booking, false);
        assertKeys(API + "movement/MovementController", "Parcel", parcel, true);
        assertKeys(API + "entry/EntryController", "Parcel", parcel, true);

        int tag = create(API + "tag/TagController", "{\"Title\":\"Fragile\"}");
        assertKeys(API + "tag/TagController", "Id", tag, true);

        int errand = create(API + "errand/ErrandController", "{\"Title\":\"Deliver\"}");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "errand/ErrandController/" + errand)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Depot", equalTo(DEPOT))
                                                 .body("Backup", equalTo(5)),
                TIMEOUT_SECONDS);
    }

    /**
     * The one row whose property holds the value carries the keys the intent names; what an event
     * writes is waited for.
     */
    private void assertKeys(String controller, String property, int value, boolean hasDepot) {
        restAssuredExecutor.execute(() -> {
            JsonPath rows = given().when()
                                   .get(controller)
                                   .then()
                                   .statusCode(200)
                                   .body("findAll { it." + property + " == " + value + " }", hasSize(1))
                                   .extract()
                                   .jsonPath();
            Map<String, Object> row = rows.getMap("find { it." + property + " == " + value + " }");
            assertThat(row).as(controller)
                           .containsEntry("Carrier", CARRIER)
                           .containsEntry("Zone", ZONE);
            if (hasDepot) {
                assertThat(row).as(controller)
                               .containsEntry("Depot", DEPOT);
            }
        }, TIMEOUT_SECONDS);
    }

    /** One run of a create-from, made exactly once: the id of the record it created. */
    private int run(String action, int parcel) {
        return post(EVENTS + action + "/run", "{\"id\":" + parcel + "}");
    }

    private int create(String controller, String body) {
        return post(controller, body);
    }

    private int post(String endpoint, String body) {
        AtomicReference<Integer> id = new AtomicReference<>();
        // a create-from answers its record as text/plain, so the body is read as JSON by hand
        restAssuredExecutor.execute(() -> id.set(JsonPath.from(given().contentType("application/json")
                                                                      .body(body)
                                                                      .when()
                                                                      .post(endpoint)
                                                                      .then()
                                                                      .statusCode(200)
                                                                      .extract()
                                                                      .asString())
                                                         .get("Id")));
        return id.get();
    }

    private void implementAction(String path, String value) {
        IResource stub = repository.getResource(projectPath(PROJECT) + "/" + path);
        assertThat(stub.exists()).as(path)
                                 .isTrue();
        String scaffolded = new String(stub.getContent(), StandardCharsets.UTF_8);
        assertThat(scaffolded).contains("return null;");
        stub.setContent(scaffolded.replace("return null;", "return " + value + ";")
                                  .getBytes(StandardCharsets.UTF_8));
    }

    private void generate(String project, String intent) {
        repository.createResource(projectPath(project) + "/app.intent", intent.getBytes(StandardCharsets.UTF_8));
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        assertThat(plan.get()).isNotEmpty()
                              .allSatisfy(generation -> assertThat(generation).containsEntry("generated", true));
    }

    private void publish(String project) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(PROJECT, CARRIERS_PROJECT)) {
            if (!repository.hasCollection(projectPath(project))) {
                continue;
            }
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(greaterThanOrEqualTo(200)));
            repository.removeCollection(projectPath(project));
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
