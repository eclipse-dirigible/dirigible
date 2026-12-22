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

import static com.codeborne.selenide.CollectionCondition.exactTexts;
import static com.codeborne.selenide.CollectionCondition.size;
import static com.codeborne.selenide.CollectionCondition.sizeGreaterThan;
import static com.codeborne.selenide.Condition.exactText;
import static com.codeborne.selenide.Condition.exist;
import static com.codeborne.selenide.Condition.hidden;
import static com.codeborne.selenide.Condition.or;
import static com.codeborne.selenide.Condition.text;
import static com.codeborne.selenide.Condition.visible;
import static com.codeborne.selenide.Selenide.$;
import static com.codeborne.selenide.Selenide.$$;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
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

import com.codeborne.selenide.ElementsCollection;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.SelenideElement;

import io.restassured.http.ContentType;

/**
 * The relation pickers of a generated application, as a user operates them. A line dialog offers
 * the values the document's lines already hold, each once (dirigible #9620). A picker over more
 * rows than its page starts with the first ones by label and says there are more (#9622), and its
 * search reaches the row called exactly the typed text among hundreds containing it (#9629) - on a
 * form and in a list's Filter, which is the same control and never drops a typed text that was not
 * picked (#9621).
 */
class RelationPickersHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "relation-pickers";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String APP = "/services/web/" + PROJECT + "/gen/pickers/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/pickers/api/";
    private static final Duration WAIT = Duration.ofSeconds(60);

    /** The cities that contain "lahti" without being called so; Lahti itself comes after them. */
    private static final int BAYS = 220;
    private static final int LAHTI = BAYS + 1;

    /** Two cities share this label. */
    private static final String SHARED = "Salo";
    private static final int SHARED_ONE = LAHTI + 1;
    private static final int SHARED_OTHER = LAHTI + 2;

    private static final String FIRST_ROWS = "First 100 shown - type to search all";
    private static final String FIRST_MATCHES = "First 100 matches shown - type more to narrow them";

    /** The open picker's list and its options as the reader sees them. */
    private static final String OPEN_LIST = "[data-slot=select-content]:not(.hidden):not(.pointer-events-none)";
    private static final String OPTIONS = OPEN_LIST + " [role=option]:not(.hidden)";

    private static final String FILTER_MENU = "[data-slot=popover]:not(.hidden)";

    private static final String INTENT = """
            name: pickers
            entities:
              - name: City
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: TaxRate
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
                relations:
                  - { name: City,    kind: manyToOne, to: City }
                  - { name: TaxRate, kind: manyToOne, to: TaxRate }
              - name: Invoice
                function: Document
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
              - name: InvoiceItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: text, type: string, length: 200 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                  - { name: TaxRate, kind: manyToOne, to: TaxRate }

            seeds:
              - name: rates
                entity: TaxRate
                rows:
                  - { id: 1, name: Standard }
                  - { id: 2, name: Reduced }
                  - { id: 3, name: Zero }
                  - { id: 4, name: Exempt }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void the_pickers_offer_every_row_and_say_when_they_do_not() {
        generateProject();
        publishProject();
        create("customer/CustomerController", Map.of("Name", "Anna", "City", LAHTI, "TaxRate", 1));
        create("customer/CustomerController", Map.of("Name", "Boris", "City", SHARED_ONE, "TaxRate", 2));
        create("customer/CustomerController", Map.of("Name", "Clara", "City", SHARED_OTHER, "TaxRate", 2));
        create("invoice/InvoiceController", Map.of("Note", "two rates"));
        for (int rate : List.of(1, 3, 1)) {
            create("invoice/InvoiceItemController", Map.of("Text", "line", "Invoice", 1, "TaxRate", rate));
        }
        ide.openHomePage();

        a_line_dialog_offers_the_values_the_lines_hold();
        a_list_filter_is_picked_and_never_drops_the_typed_text();
        // Last: an edited form asks before it is left.
        a_form_picker_starts_by_label_and_searches_everything();
    }

    private void a_line_dialog_offers_the_values_the_lines_hold() {
        browser.openPath(APP + "/Invoice/1/edit");
        // The three lines are read before Add, as for a user who sees them.
        $$("tbody tr").filterBy(text("line"))
                      .shouldHave(sizeGreaterThan(2), WAIT);
        $$("button").filterBy(visible)
                    .findBy(exactText("Add"))
                    .shouldBe(visible, WAIT)
                    .click();
        combobox($("[data-slot=dialog-overlay][data-open=true]"), "Select...").click();
        $$(OPTIONS).shouldHave(exactTexts("Exempt", "Reduced", "Standard", "Zero"), WAIT);
        hint().shouldBe(hidden);
    }

    private void a_form_picker_starts_by_label_and_searches_everything() {
        browser.openPath(APP + "/Customer/create");
        Selenide.refresh();
        combobox($("body"), "Select Tax Rate...").click();
        $$(OPTIONS).shouldHave(size(4), WAIT);
        hint().shouldBe(hidden);
        typeSearch("Zero");
        $$(OPTIONS).shouldHave(exactTexts("Zero"), WAIT);
        $$(OPTIONS).first()
                   .click();

        combobox($("body"), "Select City...").click();
        assertFirstPageOfCities();
        searchLahti();
        combobox($("body"), "Lahti").shouldBe(visible, WAIT);
    }

    private void a_list_filter_is_picked_and_never_drops_the_typed_text() {
        browser.openPath(APP + "/Customer");
        Selenide.refresh();
        assertRows("Anna", "Boris", "Clara");

        // A small target: no hint. The search typed for it must not narrow the next column's list.
        openFilter("Tax Rate");
        combobox($(FILTER_MENU), "All").click();
        $$(OPTIONS).shouldHave(exactTexts("All", "Exempt", "Reduced", "Standard", "Zero"), WAIT);
        hint().shouldBe(hidden);
        typeSearch("Zero");
        $$(OPTIONS).shouldHave(exactTexts("Zero"), WAIT);

        // Typed, not picked, and no city is called so: the menu stays open and says it.
        openFilter("City");
        combobox($(FILTER_MENU), "All").click();
        assertFirstPageOfCities();
        typeSearch("Haapa");
        apply();
        $("[data-filter-pick-error]").shouldBe(visible, WAIT)
                                     .shouldHave(exactText(pickValue("Haapa")));
        assertRows("Anna", "Boris", "Clara");

        // Two cities are called exactly so: which one is meant has to be picked, and then it is the filter.
        combobox($(FILTER_MENU), "All").click();
        typeSearch(SHARED);
        $$(OPTIONS).shouldHave(exactTexts(SHARED, SHARED), WAIT);
        apply();
        $("[data-filter-pick-error]").shouldBe(visible, WAIT)
                                     .shouldHave(exactText(pickValue(SHARED)));
        assertRows("Anna", "Boris", "Clara");
        combobox($(FILTER_MENU), "All").click();
        typeSearch(SHARED);
        $$(OPTIONS).shouldHave(exactTexts(SHARED, SHARED), WAIT);
        $$(OPTIONS).first()
                   .click();
        apply();
        $$("tbody tr").filterBy(visible)
                      .shouldHave(size(1), WAIT)
                      .first()
                      .shouldHave(or("a customer of one of the two", text("Boris"), text("Clara")));
        $$("button").findBy(exactText("Clear filters"))
                    .click();
        assertRows("Anna", "Boris", "Clara");
        openFilter("City");

        // Picked from the search: the filter is that city, which the first page does not hold.
        combobox($(FILTER_MENU), "All").click();
        searchLahti();
        $("[data-filter-pick-error]").shouldBe(hidden);
        apply();
        assertRows("Anna");
        $("[data-slot=chip]").shouldHave(text("Lahti"));

        // Typed out in full and applied at once, before the search has answered: that one city.
        $$("button").findBy(exactText("Clear filters"))
                    .click();
        assertRows("Anna", "Boris", "Clara");
        openFilter("City");
        combobox($(FILTER_MENU), "All").click();
        $$(OPTIONS).shouldHave(sizeGreaterThan(50), WAIT);
        typeSearch("lahti");
        apply();
        assertRows("Anna");

        // A chip edits its filter in the same control, and stays open the same way.
        $("[data-slot=chip] button").click();
        combobox($("[data-slot=chip]"), "Lahti").click();
        typeSearch("Haapa");
        applyIn("[data-slot=chip]");
        $("[data-slot=chip] [data-filter-pick-error]").shouldBe(visible, WAIT);
        assertRows("Anna");
    }

    /** The first hundred cities by label, whatever the order they were created in, and the hint. */
    private static void assertFirstPageOfCities() {
        $$(OPTIONS).shouldHave(sizeGreaterThan(99), WAIT);
        ElementsCollection cities = $$(OPTIONS).filterBy(text("Haapalahti"));
        cities.shouldHave(size(100));
        cities.first()
              .shouldHave(exactText("Haapalahti 001"));
        cities.last()
              .shouldHave(exactText("Haapalahti 100"));
        hint().shouldBe(visible)
              .shouldHave(exactText(FIRST_ROWS));
    }

    /** More than two hundred cities contain the text; the one called so is offered, and picked. */
    private static void searchLahti() {
        typeSearch("lahti");
        SelenideElement lahti = $$(OPTIONS).findBy(exactText("Lahti"));
        lahti.shouldBe(exist, WAIT);
        hint().shouldBe(visible)
              .shouldHave(exactText(FIRST_MATCHES));
        lahti.scrollIntoView(false)
             .click();
    }

    private static String pickValue(String typed) {
        return "No filter was applied: pick a value for \"" + typed + "\" from the list.";
    }

    private static SelenideElement hint() {
        return $(OPEN_LIST + " [data-picker-hint]");
    }

    private static void typeSearch(String term) {
        $(OPEN_LIST + " [data-slot=select-search-input]").shouldBe(visible, WAIT)
                                                         .setValue(term);
    }

    private static SelenideElement combobox(SelenideElement scope, String shown) {
        return scope.$$("button[role=combobox]")
                    .filterBy(visible)
                    .findBy(exactText(shown))
                    .shouldBe(visible, WAIT);
    }

    /** Opens the Filter menu - or steps back in the open one - and picks the column to filter by. */
    private static void openFilter(String column) {
        if ($(FILTER_MENU).exists()) {
            $(FILTER_MENU + " button[aria-label=Back]").click();
        } else {
            $$("button").findBy(exactText("Filter"))
                        .shouldBe(visible, WAIT)
                        .click();
        }
        $$(FILTER_MENU + " button").findBy(exactText(column))
                                   .shouldBe(visible, WAIT)
                                   .click();
    }

    private static void apply() {
        applyIn(FILTER_MENU);
    }

    /** Closes the picker's list, which may lie over the button, as Escape does, and presses Apply. */
    private static void applyIn(String host) {
        SelenideElement search = $(OPEN_LIST + " [data-slot=select-search-input]");
        if (search.exists()) {
            search.pressEscape();
            $(OPEN_LIST).shouldNot(exist, WAIT);
        }
        $$(host + " button").filterBy(visible)
                            .findBy(exactText("Apply"))
                            .click();
    }

    private static void assertRows(String... names) {
        ElementsCollection rows = $$("tbody tr").filterBy(visible);
        rows.shouldHave(size(names.length), WAIT);
        for (int i = 0; i < names.length; i++) {
            rows.get(i)
                .shouldHave(text(names[i]), WAIT);
        }
    }

    private void create(String controller, Map<String, Object> body) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .post(API + controller)
                                                 .then()
                                                 .statusCode(200));
    }

    /** The cities are created in the reverse order of their names. */
    private static String intent() {
        StringBuilder cities = new StringBuilder("  - name: cities\n    entity: City\n    rows:\n");
        for (int i = 1; i <= BAYS; i++) {
            cities.append(String.format("      - { id: %d, name: Haapalahti %03d }%n", i, BAYS + 1 - i));
        }
        cities.append("      - { id: ")
              .append(LAHTI)
              .append(", name: Lahti }\n");
        for (int id : List.of(SHARED_ONE, SHARED_OTHER)) {
            cities.append(String.format("      - { id: %d, name: %s }%n", id, SHARED));
        }
        return INTENT + cities;
    }

    private void generateProject() {
        String path = PROJECT_PATH + "/app.intent";
        repository.createResource(path, intent().getBytes(StandardCharsets.UTF_8));
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
    }

    private void publishProject() {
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
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
