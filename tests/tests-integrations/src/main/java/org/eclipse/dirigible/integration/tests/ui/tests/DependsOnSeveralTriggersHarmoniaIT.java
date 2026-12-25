/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

/**
 * A City picker narrowed by two triggers (issue #9619): {@code dependsOn: [{ relation: Country,
 * filterBy: Country }, { relation: Region, filterBy: Region }]} lists the cities of the Region
 * while one is picked, and those of the Country otherwise - the Region is optional, and a city may
 * have none. Driven in the generated manage form, document header and line dialog, through the
 * three states: a Country alone, a Region added, the Region cleared again.
 *
 * <p>
 * A browser is needed because the narrowing is done by the generated pages at run time. The test
 * sets the triggers through the page's Alpine data, which is where a picker's pick or its clear
 * button writes them.
 */
class DependsOnSeveralTriggersHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "depends-on-several-it";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/severaltriggers/index.html#";

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    /** The cities of Alpha, by label: one per region and one without a region. */
    private static final String ALPHA_CITIES = "Freetown,Northtown,Southtown";

    private static final String EVERY_CITY = "Easttown," + ALPHA_CITIES;

    /**
     * Address renders on the manage form, Trip on the document page and TripStop in its line dialog;
     * each carries the same three pickers. Alpha has two regions and a city in neither, Beta a city the
     * narrowing must always leave out.
     */
    private static final String INTENT_YAML =
            """
                    name: severaltriggers
                    entities:
                      - name: Country
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string, required: true, length: 60 }
                      - name: Region
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string, required: true, length: 60 }
                        relations:
                          - { name: Country, kind: manyToOne, to: Country, required: true }
                      - name: City
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string, required: true, length: 60 }
                        relations:
                          - { name: Country, kind: manyToOne, to: Country, required: true }
                          - { name: Region, kind: manyToOne, to: Region }
                      - name: Address
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: street, type: string, length: 60 }
                        relations:
                          - { name: Country, kind: manyToOne, to: Country }
                          - { name: Region, kind: manyToOne, to: Region, dependsOn: { relation: Country, filterBy: Country } }
                          - name: City
                            kind: manyToOne
                            to: City
                            dependsOn:
                              - { relation: Country, filterBy: Country }
                              - { relation: Region, filterBy: Region }
                      - name: Trip
                        function: Document
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: title, type: string, length: 60 }
                        relations:
                          - { name: Country, kind: manyToOne, to: Country }
                          - { name: Region, kind: manyToOne, to: Region, dependsOn: { relation: Country, filterBy: Country } }
                          - { name: City, kind: manyToOne, to: City, dependsOn: [{ relation: Country, filterBy: Country }, { relation: Region, filterBy: Region }] }
                      - name: TripStop
                        function: DocumentItem
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: note, type: string, length: 60 }
                        relations:
                          - { name: Trip, kind: manyToOne, to: Trip, composition: true, required: true }
                          - { name: Country, kind: manyToOne, to: Country }
                          - { name: Region, kind: manyToOne, to: Region, dependsOn: { relation: Country, filterBy: Country } }
                          - { name: City, kind: manyToOne, to: City, dependsOn: [{ relation: Country, filterBy: Country }, { relation: Region, filterBy: Region }] }
                    seeds:
                      - name: countries
                        entity: Country
                        rows:
                          - { id: 1, name: Alpha }
                          - { id: 2, name: Beta }
                      - name: regions
                        entity: Region
                        rows:
                          - { id: 1, name: North, Country: 1 }
                          - { id: 2, name: South, Country: 1 }
                          - { id: 3, name: East, Country: 2 }
                      - name: cities
                        entity: City
                        rows:
                          - { id: 1, name: Northtown, Country: 1, Region: 1 }
                          - { id: 2, name: Southtown, Country: 1, Region: 2 }
                          - { id: 3, name: Freetown, Country: 1 }
                          - { id: 4, name: Easttown, Country: 2, Region: 3 }
                      - name: trips
                        entity: Trip
                        rows:
                          - { id: 1, title: First trip }
                    """;

    /**
     * The City picker of the page whose Alpine component is {@code arguments[0]}, as {@code <labels
     * listed>|<value>}: of the page's form, or - with {@code arguments[1]} - of its open line dialog.
     * {@code pending} until the page (or the dialog) is on screen and ready for a pick.
     */
    private static final String CITY_PICKER = """
            var root = document.querySelector('[x-data="' + arguments[0] + '"]');
            if (!root || root.offsetParent === null || !window.Alpine) return 'pending';
            var page = Alpine.$data(root);
            if (arguments[1] && (!page.rowDialogOpen || page._draftInitializing)) return 'pending';
            var options = arguments[1] ? page.dialogOptionsFor('City') : (page.optionsCity || []);
            var record = arguments[1] ? page.draft : page.form;
            return options.map(function (o) { return o.text; }).join(',') + '|' + (record.City || '');
            """;

    /** Sets {@code arguments[2]} to {@code arguments[3]} in the form, or in the line dialog's draft. */
    private static final String SET_TRIGGER = """
            var page = Alpine.$data(document.querySelector('[x-data="' + arguments[0] + '"]'));
            (arguments[1] ? page.draft : page.form)[arguments[2]] = arguments[3];
            return 'set';
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_city_narrows_by_the_region_while_one_is_picked_and_by_the_country_otherwise() {
        generateAndPublish();

        // Authenticate the browser session first - a bare openPath lands on the sign-in form.
        ide.openHomePage();

        browser.openPath(APP + "/Address/create");
        assertThreeStates("manage form", "AddressFormPage", false);

        browser.openPath(APP + "/Trip/create");
        assertThreeStates("document header", "TripDocumentPage", false);

        // No trigger holds a value: every city.
        browser.openPath(APP + "/Trip/1/edit");
        assertEquals(EVERY_CITY + "|", poll("TripDocumentPage", false, EVERY_CITY + "|"), "document header: no trigger lists every city");
        // The items table's Add, called on the page: the view renders it twice, one per layout.
        Selenide.executeJavaScript("Alpine.$data(document.querySelector('[x-data=\"TripDocumentPage\"]')).openRowDialog(null);");
        assertThreeStates("line dialog", "TripDocumentPage", true);
    }

    private void assertThreeStates(String surface, String page, boolean dialog) {
        set(page, dialog, "Country", "1");
        assertEquals(ALPHA_CITIES + "|", poll(page, dialog, ALPHA_CITIES + "|"), surface + ": a Country alone lists its cities");

        // The region's only city is selected, as a single remaining option is for one trigger.
        set(page, dialog, "Region", "1");
        assertEquals("Northtown|1", poll(page, dialog, "Northtown|1"), surface + ": a picked Region narrows to its cities");

        // Cleared, the Region narrows nothing: the Country's cities again, the selection kept.
        set(page, dialog, "Region", "");
        assertEquals(ALPHA_CITIES + "|1", poll(page, dialog, ALPHA_CITIES + "|1"), surface + ": a cleared Region widens to the Country");

        // Nothing is saved, and the page stops guarding it - or the unsaved-changes guard holds the next
        // route back.
        Selenide.executeJavaScript("Alpine.$data(document.querySelector('[x-data=\"' + arguments[0] + '\"]')).clearPristine();", page);
    }

    private void set(String page, boolean dialog, String trigger, String value) {
        poll(page, dialog, null);
        assertEquals("set", Selenide.executeJavaScript(SET_TRIGGER, page, dialog, trigger, value));
    }

    /** Polls the City picker until it reads {@code expected} - or, with null, until it is ready. */
    private String poll(String page, boolean dialog, String expected) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value = "";
        do {
            value = Selenide.executeJavaScript(CITY_PICKER, page, dialog);
            if (value != null && (expected == null ? !"pending".equals(value) : expected.equals(value))) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
    }

    private void generateAndPublish() {
        String path = PROJECT_PATH + "/app.intent";
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        }
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post(GENERATE_URL)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
