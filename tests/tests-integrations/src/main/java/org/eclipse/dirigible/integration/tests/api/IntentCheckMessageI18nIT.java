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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import io.restassured.specification.RequestSpecification;

/**
 * Check messages take part in the module's i18n - dirigible #7611.
 *
 * <p>
 * A check's message used to be one literal, so a Bulgarian user read an English refusal (or an
 * English user a Bulgarian one). This generates a module whose checks author their message once, in
 * the default language, and translates them the way a label is translated - a hand-written bg-BG
 * catalog overlay under the keys the generated en-US catalog writes - then asserts on the running,
 * generated code: the en-US catalog carries every message under its stable key, a refusal (400) and
 * a warning (428) are answered in the request's {@code Accept-Language} with the placeholders
 * interpolated after translation, the body carries the key and the parameters next to the text, an
 * untranslated key and an untranslated language fall back to the default-language text.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentCheckMessageI18nIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "checkmsg";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String CUSTOMERS = API + "/customer/CustomerController";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String ITEMS = API + "/invoice/InvoiceItemController";
    private static final String UOMS = API + "/uom/UomController";
    private static final String CURRENCIES = API + "/currency/CurrencyController";
    private static final String DOCS = API + "/doc/DocController";
    private static final String APPROVE_DOC = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/ApproveDocTransition/run";
    private static final String COMPANIES = API + "/company/CompanyController";
    private static final String STORES = API + "/store/StoreController";
    private static final String RECEIPTS = API + "/receipt/ReceiptController";
    private static final String CONFIRM = "X-Confirm-Warnings";
    private static final String CATALOG = PROJECT + ":" + PROJECT + "-model.checks.";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: checkmsg
            description: check messages per language
            languages: [en, bg]

            entities:
              - name: Customer
                checks:
                  - kind: duplicate
                    fields: [name]
                    message: "A customer named {match} already exists"
                  - kind: compare
                    field: discount
                    op: le
                    value: 50
                    message: "The discount is at most 50%"
                  - { kind: compare, field: credit, op: ge, value: 0, message: "The credit is never negative" }
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: name,     type: string, length: 100 }
                  - { name: discount, type: decimal, precision: 18, scale: 2 }
                  - { name: credit,   type: decimal, precision: 18, scale: 2 }
                  - { name: iban,     type: string, length: 34, format: iban }

              - name: Invoice
                checks:
                  - id: zeroLines
                    kind: itemsCompare
                    field: price
                    op: gt
                    value: 0
                    message: "{count} line(s) at price zero"
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }

              - name: Uom
                checks:
                  - { kind: compare, field: numerator, op: gt, value: 0, message: "The numerator is greater than zero" }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: sap,       type: string, length: 6, required: true, unique: true, label: SAP Code }
                  - { name: numerator, type: decimal, precision: 18, scale: 2 }
                  - name: code
                    type: string
                    length: 3
                    label: Unit code
                    pattern: '^[A-Z]{3}$'
                    patternMessage: "The {label} is three capital letters"
                  - { name: region,    type: string, length: 2, pattern: '^[A-Z]{2}$' }

              - name: Currency
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 3 }
                  - { name: base, type: boolean, label: Base, single: { required: true } }
                  - { name: preferred, type: boolean, label: Preferred, single: { onConflict: refuse } }

              - name: InvoiceItem
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: price, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }

              - name: Company
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 50 }

              - name: Store
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: active, type: boolean }
                relations:
                  - { name: Company, kind: manyToOne, to: Company }

              - name: Receipt
                checks:
                  - { id: storeCompany, kind: agree, relations: [Store, Company], onProperty: Company,
                      message: "The store belongs to another company" }
                  - { id: activeStore, kind: forbidWhen, when: "Store.active == false", message: "This store is not active" }
                  - { id: lockedNote, kind: forbidWhen, when: ["Store == null", "note == 'locked'"],
                      message: "A locked note needs a store" }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 20 }
                relations:
                  - { name: Store,   kind: manyToOne, to: Store }
                  - { name: Company, kind: manyToOne, to: Company }

              - name: DocStatus
                kind: setting
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 40 }

              - name: Doc
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100 }
                relations:
                  - { name: Status, kind: manyToOne, to: DocStatus, function: EntityStatus, init: 1 }
                lifecycle:
                  edges:
                    - { from: DRAFT, to: [SUBMITTED] }
                    - { from: SUBMITTED, to: [APPROVED, CANCELLED] }

            transitions:
              - { name: ApproveDoc, forEntity: Doc, from: [2], setStatus: 3, label: Approve }

            seeds:
              - name: doc-statuses
                entity: DocStatus
                rows:
                  - { id: 1, name: Draft }
                  - { id: 2, name: Submitted }
                  - { id: 3, name: Approved }
                  - { id: 4, name: Cancelled }
              - name: doc-statuses-bg
                entity: DocStatus
                language: bg
                rows:
                  - { id: 1, name: "Чернова" }
                  - { id: 2, name: "Подаден" }
                  - { id: 3, name: "Одобрен" }
                  - { id: 4, name: "Отказан" }
            """;

    /**
     * A translator's overlay: the bg-BG catalog translates three of the four messages by their keys and
     * leaves {@code Customer_compare_credit_ge} untranslated, so that one falls back to the default
     * text. The {@code zeroLines} translation moves {@code {count}}, the i18next spelling included.
     */
    private static final String BG_OVERLAY = """
            {
              "checkmsg-model": {
                "checks": {
                  "Customer_duplicate_name": "Вече има клиент с име {match}",
                  "Customer_compare_discount_le": "Отстъпката е най-много 50%",
                  "Invoice_zeroLines": "Редове с нулева цена: {{count}}"
                }
              }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    /**
     * The refusals of one property's value - a required value left out, a too long one, a repeated
     * unique one - are translated like a check's, naming the field and the entity by their translated
     * labels, and every refusal about one field (a {@code compare} too) names it in the body -
     * dirigible #8596, #8597. An IBAN whose check digits fail is one of them (#8302).
     */
    @Test
    void field_refusals_are_answered_in_the_request_language_and_name_their_field() {
        generateProject();
        JsonObject generated = generatedCatalog();
        JsonObject checks = generated.getAsJsonObject("checks");
        assertEquals("The '{label}' property is required", checks.get("fieldRequired")
                                                                 .getAsString());
        assertEquals("{entity} with this '{label}' already exists", checks.get("fieldDuplicate")
                                                                          .getAsString());
        assertEquals("The value of '{label}' is not a valid IBAN", checks.get("fieldIban")
                                                                         .getAsString());
        String sapKey = textKey(generated, "SAP Code");
        String uomKey = entityKey(generated, "UOM");
        String uomLabel = generated.getAsJsonObject("t")
                                   .get(uomKey)
                                   .getAsString();
        // The translator's overlay: fieldTooLong is left untranslated, so it falls back to the platform's
        // translation (#8775). The entity's label is title-cased as a label is, and the duplicate sentence
        // opts into lower case where the label sits inside it (#8777) - "САП" an acronym that keeps its
        // capitals.
        writeResource(PROJECT_PATH + "/i18n/bg-BG/checkmsg.model.json", """
                {
                  "checkmsg-model": {
                    "checks": {
                      "fieldRequired": "Полето '{label}' е задължително",
                      "fieldDuplicate": "Вече съществува {entity, lowercase} с това {label, lowercase}",
                      "fieldIban": "Стойността на '{label}' не е валиден IBAN"
                    },
                    "t": { "%s": "САП код", "%s": "Мерна единица" }
                  }
                }
                """.formatted(sapKey, uomKey));
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        refused(UOMS, "{}", "bg", 400).body("message", equalTo("Полето 'САП код' е задължително"))
                                      .body("messageKey", equalTo(CATALOG + "fieldRequired"))
                                      .body("field", equalTo("Sap"));
        refused(UOMS, "{}", "en", 400).body("message", equalTo("The 'SAP Code' property is required"));
        refused(UOMS, "{\"Sap\":\"TOOLONGX\"}", "bg", 400)
                                                          .body("message",
                                                                  equalTo("Полето „САП код“ надвишава максималната дължина от 6 знака"))
                                                          .body("field", equalTo("Sap"));
        // A compare about one field names it, so the form marks it (#8597).
        refused(UOMS, "{\"Sap\":\"M\",\"Numerator\":0}", "bg", 400).body("message", equalTo("The numerator is greater than zero"))
                                                                   .body("field", equalTo("Numerator"));

        // An IBAN of the right shape whose check digits fail (#8302).
        refused(CUSTOMERS, "{\"Name\":\"Iban\",\"Iban\":\"BG00BNBG96611020345678\"}", "bg", 400).body("message",
                equalTo("Стойността на 'Iban' не е валиден IBAN"))
                                                                                                .body("messageKey",
                                                                                                        equalTo(CATALOG + "fieldIban"))
                                                                                                .body("field", equalTo("Iban"));
        // Check digits no IBAN has, 00, congruent to the valid 97 of the same account (#9568).
        refused(CUSTOMERS, "{\"Name\":\"Iban\",\"Iban\":\"BG00BNBG96611020345081\"}", "bg", 400).body("messageKey",
                equalTo(CATALOG + "fieldIban"));
        create(CUSTOMERS, "{\"Name\":\"Iban\",\"Iban\":\"BG80BNBG96611020345678\"}", null, "en");

        create(UOMS, "{\"Sap\":\"KG\",\"Numerator\":1}", null, "en");
        refused(UOMS, "{\"Sap\":\"KG\",\"Numerator\":1}", "bg", 409)
                                                                    .body("message",
                                                                            equalTo("Вече съществува мерна единица с това САП код"))
                                                                    .body("messageKey", equalTo(CATALOG + "fieldDuplicate"))
                                                                    .body("field", equalTo("Sap"));
        refused(UOMS, "{\"Sap\":\"KG\",\"Numerator\":1}", "en", 409).body("message",
                equalTo(uomLabel + " with this 'SAP Code' already exists"));
    }

    /**
     * dirigible #8775: a transition asked from a wrong status and a status move the lifecycle does not
     * allow are answered in the reader's language - the sentence from the platform catalog, which the
     * project does not translate, the action and the entity by the project's labels and the statuses by
     * their rows' translations - with the key, and for the move the status as its field. The
     * transition's body keeps the older {@code error} key beside {@code message}.
     */
    @Test
    void a_status_refusal_is_answered_in_the_request_language_with_translated_labels() {
        generateProject();
        JsonObject generated = generatedCatalog();
        assertEquals("{action} is allowed only from {allowed} - this {entity} is {status}", generated.getAsJsonObject("checks")
                                                                                                     .get("actionStatusNotAllowed")
                                                                                                     .getAsString());
        String docKey = entityKey(generated, "_DOC");
        writeResource(PROJECT_PATH + "/i18n/bg-BG/checkmsg.model.json", """
                {
                  "checkmsg-model": {
                    "t": { "%s": "документ" },
                    "actions": { "ApproveDoc": "Одобри" }
                  }
                }
                """.formatted(docKey));
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int doc = create(DOCS, "{\"Note\":\"draft\"}", null, "en");
        String notAllowed = "„Одобри“ е разрешено само от статус Подаден - този запис „документ“ е в статус Чернова";
        restAssuredExecutor.execute(() -> request(null, "bg").body("{\"id\":" + doc + "}")
                                                             .when()
                                                             .post(APPROVE_DOC)
                                                             .then()
                                                             .statusCode(409)
                                                             .body("message", equalTo(notAllowed))
                                                             .body("error", equalTo("Conflict"))
                                                             .body("messageKey", equalTo(CATALOG + "actionStatusNotAllowed"))
                                                             .body("messageParams.status", equalTo("Чернова")),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> request(null, "en").body("{\"id\":" + doc + "}")
                                                             .when()
                                                             .post(APPROVE_DOC)
                                                             .then()
                                                             .statusCode(409)
                                                             .body("message",
                                                                     equalTo("Approve is allowed only from Submitted - this Doc is Draft")),
                TIMEOUT_SECONDS);

        restAssuredExecutor.execute(() -> request(null, "bg").body("{\"Id\":" + doc + ",\"Note\":\"draft\",\"Status\":4}")
                                                             .when()
                                                             .put(DOCS + "/" + doc)
                                                             .then()
                                                             .statusCode(400)
                                                             .body("message", equalTo(
                                                                     "Този запис „документ“ не може да премине от Чернова към Отказан"
                                                                             + " - жизненият му цикъл не позволява тази стъпка"))
                                                             .body("messageKey", equalTo(CATALOG + "lifecycleMove"))
                                                             .body("field", equalTo("Status")),
                TIMEOUT_SECONDS);
    }

    /**
     * dirigible #8911: an {@code agree} whose side is the record's own to-one, and a {@code forbidWhen}
     * whose terms all read one own property (here one hop through it), name that property in their
     * refusal, so the form marks it - in every language. A {@code forbidWhen} over two properties has
     * no single field and keeps the banner.
     */
    @Test
    void agree_and_forbid_when_refusals_name_their_single_field() {
        generateProject();
        writeResource(PROJECT_PATH + "/i18n/bg-BG/checkmsg.model.json", """
                {
                  "checkmsg-model": {
                    "checks": {
                      "Receipt_storeCompany": "Складът е на друга фирма",
                      "Receipt_activeStore": "Този склад не е активен"
                    }
                  }
                }
                """);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int acme = create(COMPANIES, "{\"Name\":\"Acme\"}", null, "en");
        int other = create(COMPANIES, "{\"Name\":\"Other\"}", null, "en");
        int active = create(STORES, "{\"Active\":true,\"Company\":" + acme + "}", null, "en");
        int closed = create(STORES, "{\"Active\":false,\"Company\":" + acme + "}", null, "en");

        String foreignCompany = "{\"Store\":" + active + ",\"Company\":" + other + "}";
        refused(RECEIPTS, foreignCompany, "bg", 400).body("message", equalTo("Складът е на друга фирма"))
                                                    .body("messageKey", equalTo(CATALOG + "Receipt_storeCompany"))
                                                    .body("field", equalTo("Company"));
        refused(RECEIPTS, foreignCompany, "en", 400).body("message", equalTo("The store belongs to another company"))
                                                    .body("field", equalTo("Company"));

        String closedStore = "{\"Store\":" + closed + ",\"Company\":" + acme + "}";
        refused(RECEIPTS, closedStore, "bg", 400).body("message", equalTo("Този склад не е активен"))
                                                 .body("messageKey", equalTo(CATALOG + "Receipt_activeStore"))
                                                 .body("field", equalTo("Store"));
        refused(RECEIPTS, closedStore, "en", 400).body("message", equalTo("This store is not active"))
                                                 .body("field", equalTo("Store"));

        refused(RECEIPTS, "{\"Note\":\"locked\"}", "en", 400).body("message", equalTo("A locked note needs a store"))
                                                             .body("messageKey", equalTo(CATALOG + "Receipt_lockedNote"))
                                                             .body("field", nullValue());
        create(RECEIPTS, "{\"Store\":" + active + ",\"Company\":" + acme + "}", null, "en");
    }

    /**
     * dirigible #8700: the refusal to leave a {@code single: { required: true }} flag without a holder
     * - an update un-flagging it, a delete of it - is the shared {@code fieldSingleRequired} sentence,
     * translated like the other field refusals and naming the entity and the flag by their translated
     * labels, with the flag as {@code field}.
     */
    @Test
    void a_required_single_flags_refusal_is_answered_in_the_request_language() {
        generateProject();
        JsonObject generated = generatedCatalog();
        assertEquals("One {entity} must stay '{label}' - mark another one '{label}' first", generated.getAsJsonObject("checks")
                                                                                                     .get("fieldSingleRequired")
                                                                                                     .getAsString());
        String baseKey = textKey(generated, "Base");
        String currencyKey = entityKey(generated, "CURRENCY");
        String currencyLabel = generated.getAsJsonObject("t")
                                        .get(currencyKey)
                                        .getAsString();
        writeResource(PROJECT_PATH + "/i18n/bg-BG/checkmsg.model.json", """
                {
                  "checkmsg-model": {
                    "checks": {
                      "fieldSingleRequired": "Поне една {entity} трябва да е '{label}' - първо отбележете друга като '{label}'"
                    },
                    "t": { "%s": "Основна", "%s": "валута" }
                  }
                }
                """.formatted(baseKey, currencyKey));
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        create(CURRENCIES, "{\"Code\":\"USD\",\"Base\":false}", null, "en");
        int euro = create(CURRENCIES, "{\"Code\":\"EUR\",\"Base\":true}", null, "en");
        String bg = "Поне една валута трябва да е 'Основна' - първо отбележете друга като 'Основна'";
        restAssuredExecutor.execute(() -> request(null, "bg").body("{\"Id\":" + euro + ",\"Code\":\"EUR\",\"Base\":false}")
                                                             .when()
                                                             .put(CURRENCIES + "/" + euro)
                                                             .then()
                                                             .statusCode(400)
                                                             .body("message", equalTo(bg))
                                                             .body("messageKey", equalTo(CATALOG + "fieldSingleRequired"))
                                                             .body("field", equalTo("Base")),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> request(null, "bg").when()
                                                             .delete(CURRENCIES + "/" + euro)
                                                             .then()
                                                             .statusCode(400)
                                                             .body("message", equalTo(bg))
                                                             .body("field", equalTo("Base")),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> request(null, "en").when()
                                                             .delete(CURRENCIES + "/" + euro)
                                                             .then()
                                                             .statusCode(400)
                                                             .body("message",
                                                                     equalTo("One " + currencyLabel
                                                                             + " must stay 'Base' - mark another one 'Base' first")),
                TIMEOUT_SECONDS);
    }

    /**
     * dirigible #8101 / #8700: a refusing {@code single:} flag another record holds is refused 409 with
     * the shared {@code fieldSingleTaken} sentence, translated like the other field refusals and naming
     * the entity and the flag by their translated labels, with the flag as {@code field}.
     */
    @Test
    void a_taken_single_flags_refusal_is_answered_in_the_request_language() {
        generateProject();
        JsonObject generated = generatedCatalog();
        assertEquals("Another {entity} is already '{label}'", generated.getAsJsonObject("checks")
                                                                       .get("fieldSingleTaken")
                                                                       .getAsString());
        String preferredKey = textKey(generated, "Preferred");
        String currencyKey = entityKey(generated, "CURRENCY");
        String currencyLabel = generated.getAsJsonObject("t")
                                        .get(currencyKey)
                                        .getAsString();
        writeResource(PROJECT_PATH + "/i18n/bg-BG/checkmsg.model.json", """
                {
                  "checkmsg-model": {
                    "checks": {
                      "fieldSingleTaken": "Друга {entity} вече е '{label}'"
                    },
                    "t": { "%s": "Предпочитана", "%s": "валута" }
                  }
                }
                """.formatted(preferredKey, currencyKey));
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        create(CURRENCIES, "{\"Code\":\"EUR\",\"Base\":true,\"Preferred\":true}", null, "en");
        restAssuredExecutor.execute(() -> request(null, "bg").body("{\"Code\":\"USD\",\"Base\":false,\"Preferred\":true}")
                                                             .when()
                                                             .post(CURRENCIES)
                                                             .then()
                                                             .statusCode(409)
                                                             .body("message", equalTo("Друга валута вече е 'Предпочитана'"))
                                                             .body("messageKey", equalTo(CATALOG + "fieldSingleTaken"))
                                                             .body("field", equalTo("Preferred")),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> request(null, "en").body("{\"Code\":\"USD\",\"Base\":false,\"Preferred\":true}")
                                                             .when()
                                                             .post(CURRENCIES)
                                                             .then()
                                                             .statusCode(409)
                                                             .body("message",
                                                                     equalTo("Another " + currencyLabel + " is already 'Preferred'")),
                TIMEOUT_SECONDS);
    }

    /**
     * dirigible #7749: a pattern carrying the author's message refuses with it - seeded into the en-US
     * catalog, translated by the language catalog, naming its field - while a pattern without one keeps
     * the generic sentence.
     */
    @Test
    void a_pattern_refusal_reads_as_its_authors_message() {
        generateProject();
        JsonObject checks = generatedCatalog().getAsJsonObject("checks");
        assertEquals("The {label} is three capital letters", checks.get("Uom_pattern_Code")
                                                                   .getAsString());
        assertFalse(checks.has("Uom_pattern_Region"), "a pattern without a message seeds no entry");
        writeResource(PROJECT_PATH + "/i18n/bg-BG/checkmsg.model.json", """
                {
                  "checkmsg-model": {
                    "checks": { "Uom_pattern_Code": "Кодът на единицата е от три главни латински букви" }
                  }
                }
                """);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        refused(UOMS, "{\"Sap\":\"M\",\"Numerator\":1,\"Code\":\"kg1\"}", "en", 400)
                                                                                    .body("message", equalTo(
                                                                                            "The Unit code is three capital letters"))
                                                                                    .body("messageKey",
                                                                                            equalTo(CATALOG + "Uom_pattern_Code"))
                                                                                    .body("field", equalTo("Code"));
        refused(UOMS, "{\"Sap\":\"M\",\"Numerator\":1,\"Code\":\"kg1\"}", "bg", 400).body("message",
                equalTo("Кодът на единицата е от три главни латински букви"))
                                                                                    .body("field", equalTo("Code"));
        refused(UOMS, "{\"Sap\":\"M\",\"Numerator\":1,\"Region\":\"bg\"}", "en", 400).body("message",
                equalTo("The value of 'Region' does not match the required pattern '^[A-Z]{2}$'"))
                                                                                     .body("messageKey", equalTo(CATALOG + "fieldPattern"))
                                                                                     .body("field", equalTo("Region"));
        create(UOMS, "{\"Sap\":\"M\",\"Numerator\":1,\"Code\":\"KGM\",\"Region\":\"BG\"}", null, "en");
    }

    @Test
    void check_messages_are_answered_in_the_request_language() {
        generateProject();
        assertGeneratedCatalog();
        writeResource(PROJECT_PATH + "/i18n/bg-BG/checkmsg.model.json", BG_OVERLAY);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // A refusal translated by the language's catalog: each reader gets their own, with the key next to
        // it.
        refused("{\"Name\":\"Acme\",\"Discount\":60}", "bg").body("message", equalTo("Отстъпката е най-много 50%"))
                                                            .body("messageKey", equalTo(CATALOG + "Customer_compare_discount_le"));
        refused("{\"Name\":\"Acme\",\"Discount\":60}", "en").body("message", equalTo("The discount is at most 50%"));
        refused("{\"Name\":\"Acme\",\"Discount\":60}", "bg-BG").body("message", equalTo("Отстъпката е най-много 50%"));
        // A language the module does not translate falls back to the default-language text.
        refused("{\"Name\":\"Acme\",\"Discount\":60}", "de").body("message", equalTo("The discount is at most 50%"));
        refused("{\"Name\":\"Acme\",\"Discount\":60}", null).body("message", equalTo("The discount is at most 50%"));

        // A key the language's catalog does not translate falls back to the default-language text.
        refused("{\"Name\":\"Acme\",\"Credit\":-1}", "bg").body("message", equalTo("The credit is never negative"))
                                                          .body("messageKey", equalTo(CATALOG + "Customer_compare_credit_ge"));
        refused("{\"Name\":\"Acme\",\"Credit\":-1}", "en").body("message", equalTo("The credit is never negative"));

        // A warning: translated, {match} interpolated AFTER translation, key and params in the body.
        create(CUSTOMERS, "{\"Name\":\"Acme\"}", null, "en");
        warned(CUSTOMERS, "{\"Name\":\"Acme\"}", "bg").body("warnings", hasSize(1))
                                                      .body("warnings[0].code", equalTo("Customer_duplicate_name"))
                                                      .body("warnings[0].message", equalTo("Вече има клиент с име Acme"))
                                                      .body("warnings[0].messageKey", equalTo(CATALOG + "Customer_duplicate_name"))
                                                      .body("warnings[0].messageParams.match", equalTo("Acme"));
        warned(CUSTOMERS, "{\"Name\":\"Acme\"}", "en").body("warnings[0].message", equalTo("A customer named Acme already exists"));

        // An explicit id names the key and the code (#9126); {count} lands where the translation put it.
        int invoice = create(INVOICES, "{\"Note\":\"October\"}", null, "en");
        create(ITEMS, "{\"Invoice\":" + invoice + ",\"Price\":0}", null, "en");
        create(ITEMS, "{\"Invoice\":" + invoice + ",\"Price\":0}", null, "en");
        AtomicReference<io.restassured.response.ValidatableResponse> response = new AtomicReference<>();
        restAssuredExecutor.execute(() -> response.set(request(null, "bg").body("{\"Note\":\"October, final\"}")
                                                                          .when()
                                                                          .put(INVOICES + "/" + invoice)
                                                                          .then()
                                                                          .statusCode(428)),
                TIMEOUT_SECONDS);
        response.get()
                .body("warnings[0].code", equalTo("Invoice_zeroLines"))
                .body("warnings[0].message", equalTo("Редове с нулева цена: 2"))
                .body("warnings[0].messageKey", equalTo(CATALOG + "Invoice_zeroLines"))
                .body("warnings[0].messageParams.count", equalTo(2));
    }

    /**
     * The generated en-US catalog carries every check message in the default language under the key the
     * generated code resolves - the entry a translator copies into another language's catalog.
     */
    private void assertGeneratedCatalog() {
        JsonObject checks = generatedCatalog().getAsJsonObject("checks");
        assertEquals("A customer named {match} already exists", checks.get("Customer_duplicate_name")
                                                                      .getAsString());
        assertEquals("The discount is at most 50%", checks.get("Customer_compare_discount_le")
                                                          .getAsString());
        assertEquals("The credit is never negative", checks.get("Customer_compare_credit_ge")
                                                           .getAsString());
        assertEquals("{count} line(s) at price zero", checks.get("Invoice_zeroLines")
                                                            .getAsString());
    }

    /** The generated en-US catalog of the model. */
    private JsonObject generatedCatalog() {
        IResource catalog = repository.getResource(PROJECT_PATH + "/i18n/en-US/checkmsg.model.json");
        assertTrue(catalog.exists(), "the en-US catalog of the model was not generated");
        return JsonParser.parseString(new String(catalog.getContent(), StandardCharsets.UTF_8))
                         .getAsJsonObject()
                         .getAsJsonObject("checkmsg-model");
    }

    /** The key the generated catalog writes a label under, found by its default-language text. */
    private static String textKey(JsonObject catalog, String label) {
        return catalog.getAsJsonObject("t")
                      .entrySet()
                      .stream()
                      .filter(entry -> entry.getValue()
                                            .isJsonPrimitive()
                              && label.equals(entry.getValue()
                                                   .getAsString()))
                      .map(Map.Entry::getKey)
                      .findFirst()
                      .orElseThrow(() -> new AssertionError("the generated catalog carries no label [" + label + "]: " + catalog));
    }

    /**
     * The key the generated catalog writes an entity's singular label under - the one with a plural
     * sibling.
     */
    private static String entityKey(JsonObject catalog, String table) {
        JsonObject texts = catalog.getAsJsonObject("t");
        return texts.keySet()
                    .stream()
                    .filter(key -> key.endsWith(table) && texts.has(key + "_plural"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the generated catalog carries no label of [" + table + "]: " + catalog));
    }

    private io.restassured.response.ValidatableResponse refused(String controller, String body, String language, int status) {
        AtomicReference<io.restassured.response.ValidatableResponse> response = new AtomicReference<>();
        restAssuredExecutor.execute(() -> response.set(request(null, language).body(body)
                                                                              .when()
                                                                              .post(controller)
                                                                              .then()
                                                                              .statusCode(status)),
                TIMEOUT_SECONDS);
        return response.get();
    }

    private io.restassured.response.ValidatableResponse refused(String body, String language) {
        AtomicReference<io.restassured.response.ValidatableResponse> response = new AtomicReference<>();
        restAssuredExecutor.execute(() -> response.set(request(null, language).body(body)
                                                                              .when()
                                                                              .post(CUSTOMERS)
                                                                              .then()
                                                                              .statusCode(400)),
                TIMEOUT_SECONDS);
        return response.get();
    }

    private int create(String controller, String body, String confirm, String language) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(request(confirm, language).body(body)
                                                                           .when()
                                                                           .post(controller)
                                                                           .then()
                                                                           .statusCode(200)
                                                                           .extract()
                                                                           .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private io.restassured.response.ValidatableResponse warned(String controller, String body, String language) {
        AtomicReference<io.restassured.response.ValidatableResponse> response = new AtomicReference<>();
        restAssuredExecutor.execute(() -> response.set(request(null, language).body(body)
                                                                              .when()
                                                                              .post(controller)
                                                                              .then()
                                                                              .statusCode(428)
                                                                              .body("errorType", equalTo("ConfirmationRequired"))),
                TIMEOUT_SECONDS);
        return response.get();
    }

    private static RequestSpecification request(String confirm, String language) {
        RequestSpecification request = given().contentType("application/json");
        if (language != null) {
            request = request.header("Accept-Language", language);
        }
        return confirm == null ? request : request.header(CONFIRM, confirm);
    }

    private void generateProject() {
        writeResource(PROJECT_PATH + "/app.intent", INTENT_YAML);
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          // Every attribute the model sets is read by a template or claimed by a stage
                                                          // (#9123).
                                                          .body("warnings", not(hasItem(containsString("no generation stage claims it"))))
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
    }

    private void writeResource(String path, String content) {
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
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
