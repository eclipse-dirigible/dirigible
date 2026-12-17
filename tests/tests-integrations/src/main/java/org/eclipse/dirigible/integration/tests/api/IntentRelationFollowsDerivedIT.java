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
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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

import io.restassured.response.Response;

/**
 * A following to-one with a fallback, and a read-only following to-one - dirigible #9475.
 *
 * <p>
 * {@code SettlementClass: { of: Parent.SettlementClass, otherwise: None }} on an account takes the
 * seeded class None when the account has no parent, or its parent has no class; a class a caller
 * sends is still kept. {@code Category: lookup(id, substring(number, 1, 1))} beside
 * {@code readOnly: true} is derived by the repository on every create and every update: a value a
 * caller sends is not taken, a renumbering moves it, and a number no category corresponds to is
 * refused with a 400 naming the number. A write that does not pass a generated controller - the
 * repository's {@code save} and {@code updateWithoutEvent}, called here by a hand-written
 * controller of the project - derives it as well.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRelationFollowsDerivedIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "followsderived";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ACCOUNTS = API + "/account/AccountController";
    private static final String LEDGERS = API + "/ledger/LedgerController";
    private static final String SHEETS = API + "/sheet/SheetController";
    private static final String SYSTEM_WRITES = "/services/java/" + PROJECT + "/custom/api/SystemWrites";
    private static final long TIMEOUT_SECONDS = 90;

    private static final int NONE = 1;
    private static final int CUSTOMERS = 2;
    private static final int ASSETS = 1;
    private static final int EXPENSES = 5;

    private static final String INTENT_YAML = """
            name: followsderived
            description: an account's class falls back to None, and its category is derived from its number

            entities:
              - name: Category
                fields:
                  - { name: id,   type: integer, primaryKey: true }
                  - { name: name, type: string, length: 60 }
              - name: SettlementClass
                fields:
                  - { name: id,   type: integer, primaryKey: true }
                  - { name: name, type: string, length: 60 }
              - name: Account
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20, required: true }
                relations:
                  - { name: Parent, kind: manyToOne, to: Account, follows: "longestPrefix(number)" }
                  - name: SettlementClass
                    kind: manyToOne
                    to: SettlementClass
                    required: true
                    follows: { of: Parent.SettlementClass, otherwise: None }
                  - name: Category
                    kind: manyToOne
                    to: Category
                    required: true
                    readOnly: true
                    follows: "lookup(id, substring(number, 1, 1))"
                  - { name: Group, kind: manyToOne, to: Category }
              - name: Ledger
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account }
                  - name: SettlementClass
                    kind: manyToOne
                    to: SettlementClass
                    readOnly: true
                    follows: { of: Account.SettlementClass, otherwise: 1 }
              - name: Sheet
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account }
                  - { name: Group, kind: manyToOne, to: Category, required: true, readOnly: true, follows: "Account.Group" }

            seeds:
              - name: categories
                entity: Category
                rows:
                  - { id: 1, name: Assets }
                  - { id: 5, name: Expenses }
              - name: classes
                entity: SettlementClass
                rows:
                  - { id: 1, name: None }
                  - { id: 2, name: Customers }
            """;

    /**
     * The writes that pass no generated controller: the repository's own create, and the system update
     * a workflow step makes.
     */
    private static final String SYSTEM_WRITES_JAVA = """
            package custom.api;

            import java.util.Map;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.http.Body;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.Post;

            import gen.followsderived.data.account.AccountEntity;
            import gen.followsderived.data.account.AccountRepository;

            @Controller
            @Component
            public class SystemWrites {

                private final AccountRepository accounts;

                public SystemWrites(AccountRepository accounts) {
                    this.accounts = accounts;
                }

                @Post("/accounts")
                public Map<String, Object> save(@Body Map<String, Object> body) {
                    AccountEntity account = new AccountEntity();
                    account.Number = (String) body.get("Number");
                    account.Category = ((Number) body.get("Category")).intValue();
                    return Map.of("Id", accounts.save(account).Id);
                }

                @Post("/accounts/{id}/number")
                public Map<String, Object> renumber(@PathParam("id") Integer id, @Body Map<String, Object> body) {
                    AccountEntity account = accounts.findById(id);
                    account.Number = (String) body.get("Number");
                    return Map.of("Id", accounts.updateWithoutEvent(account).Id);
                }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_following_relation_takes_its_fallback_only_when_nothing_matches() {
        deployProject();
        // No account is a prefix of 16, so there is no parent to take the class from.
        int sixteen = create(ACCOUNTS, "{\"Number\":\"16\"}");
        assertNull(readInt(ACCOUNTS + "/" + sixteen, "Parent"));
        assertEquals(NONE, readInt(ACCOUNTS + "/" + sixteen, "SettlementClass"), "nothing to follow gives the fallback");

        // A class the caller sends is kept, and a child follows it - the fallback is not taken.
        int five = create(ACCOUNTS, "{\"Number\":\"5\",\"SettlementClass\":" + CUSTOMERS + "}");
        assertEquals(CUSTOMERS, readInt(ACCOUNTS + "/" + five, "SettlementClass"));
        int fiftyOne = create(ACCOUNTS, "{\"Number\":\"51\"}");
        assertEquals(five, readInt(ACCOUNTS + "/" + fiftyOne, "Parent"));
        assertEquals(CUSTOMERS, readInt(ACCOUNTS + "/" + fiftyOne, "SettlementClass"), "the parent's class, not the fallback");

        // An update that leaves the class out keeps the stored one; one that sends a class sets it.
        update(ACCOUNTS + "/" + sixteen, "{\"Id\":" + sixteen + ",\"Number\":\"17\"}");
        assertEquals(NONE, readInt(ACCOUNTS + "/" + sixteen, "SettlementClass"));
        update(ACCOUNTS + "/" + sixteen, "{\"Id\":" + sixteen + ",\"Number\":\"17\",\"SettlementClass\":" + CUSTOMERS + "}");
        assertEquals(CUSTOMERS, readInt(ACCOUNTS + "/" + sixteen, "SettlementClass"));
    }

    @Test
    void a_read_only_following_relation_is_derived_on_create_and_on_update() {
        deployProject();
        // The category a caller sends is not taken: the number says Expenses.
        int account = create(ACCOUNTS, "{\"Number\":\"5010\",\"Category\":" + ASSETS + "}");
        assertEquals(EXPENSES, readInt(ACCOUNTS + "/" + account, "Category"));

        // A renumbering moves it, whatever the request carries for it.
        update(ACCOUNTS + "/" + account, "{\"Id\":" + account + ",\"Number\":\"1010\",\"Category\":" + EXPENSES + "}");
        assertEquals(ASSETS, readInt(ACCOUNTS + "/" + account, "Category"));
        update(ACCOUNTS + "/" + account, "{\"Id\":" + account + ",\"Number\":\"5011\"}");
        assertEquals(EXPENSES, readInt(ACCOUNTS + "/" + account, "Category"));

        // A number no category corresponds to is refused, naming the number - on create and on update.
        restAssuredExecutor.execute(() -> assertNoMatch(given().contentType("application/json")
                                                               .body("{\"Number\":\"9000\"}")
                                                               .when()
                                                               .post(ACCOUNTS)),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> assertNoMatch(given().contentType("application/json")
                                                               .body("{\"Id\":" + account + ",\"Number\":\"9001\",\"Category\":" + EXPENSES
                                                                       + "}")
                                                               .when()
                                                               .put(ACCOUNTS + "/" + account)),
                TIMEOUT_SECONDS);
        assertEquals(EXPENSES, readInt(ACCOUNTS + "/" + account, "Category"), "the refused update stored nothing");
    }

    @Test
    void a_write_that_passes_no_generated_controller_derives_the_relation_too() {
        deployProject();
        int account = create(SYSTEM_WRITES + "/accounts", "{\"Number\":\"5020\",\"Category\":" + ASSETS + "}");
        assertEquals(EXPENSES, readInt(ACCOUNTS + "/" + account, "Category"), "the repository's save derives it");
        assertEquals(NONE, readInt(ACCOUNTS + "/" + account, "SettlementClass"), "and gives the fallback");

        create(SYSTEM_WRITES + "/accounts/" + account + "/number", "{\"Number\":\"1020\"}");
        assertEquals(ASSETS, readInt(ACCOUNTS + "/" + account, "Category"), "a system update derives it again");
    }

    @Test
    void a_read_only_relation_following_another_takes_its_record_its_fallback_or_refuses() {
        deployProject();
        int customers = create(ACCOUNTS, "{\"Number\":\"11\",\"SettlementClass\":" + CUSTOMERS + ",\"Group\":" + ASSETS + "}");
        int plain = create(ACCOUNTS, "{\"Number\":\"12\"}");

        // readOnly with a fallback: the account's class, None without an account, never the request's.
        int ledger = create(LEDGERS, "{\"Code\":\"L1\",\"Account\":" + customers + ",\"SettlementClass\":" + NONE + "}");
        assertEquals(CUSTOMERS, readInt(LEDGERS + "/" + ledger, "SettlementClass"));
        update(LEDGERS + "/" + ledger, "{\"Id\":" + ledger + ",\"Code\":\"L1\",\"SettlementClass\":" + CUSTOMERS + "}");
        assertEquals(NONE, readInt(LEDGERS + "/" + ledger, "SettlementClass"), "without an account there is nothing to follow");
        update(LEDGERS + "/" + ledger, "{\"Id\":" + ledger + ",\"Code\":\"L1\",\"Account\":" + customers + "}");
        assertEquals(CUSTOMERS, readInt(LEDGERS + "/" + ledger, "SettlementClass"));

        // readOnly and required, without a fallback: the picked account's group, or a 400 naming it.
        int sheet = create(SHEETS, "{\"Code\":\"S1\",\"Account\":" + customers + "}");
        assertEquals(ASSETS, readInt(SHEETS + "/" + sheet, "Group"));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Code\":\"S2\",\"Account\":" + plain + "}")
                                                 .when()
                                                 .post(SHEETS)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("messageKey", endsWith(".checks.fieldFollowsNone"))
                                                 .body("field", equalTo("Account"))
                                                 .body("message", equalTo("The selected 'Account' has no Group")),
                TIMEOUT_SECONDS);
        // No account at all is the ordinary missing value.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Code\":\"S3\"}")
                                                 .when()
                                                 .post(SHEETS)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("messageKey", endsWith(".checks.fieldRequired"))
                                                 .body("field", equalTo("Group")),
                TIMEOUT_SECONDS);
    }

    private static void assertNoMatch(Response response) {
        response.then()
                .statusCode(400)
                .body("messageKey", endsWith(".checks.fieldFollowsNoMatch"))
                .body("field", equalTo("Number"))
                .body("message", containsString("No Category corresponds to the 'Number' 900"));
    }

    /** The number a record holds for a property, or {@code null} when it holds none. */
    private Integer readInt(String url, String property) {
        AtomicReference<Integer> value = new AtomicReference<>();
        restAssuredExecutor.execute(() -> value.set(given().when()
                                                           .get(url)
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .path(property)),
                TIMEOUT_SECONDS);
        return value.get();
    }

    private int create(String url, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(url)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void update(String url, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .put(url)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private void deployProject() {
        writeProjectFile("app.intent", INTENT_YAML);
        writeProjectFile("custom/api/SystemWrites.java", SYSTEM_WRITES_JAVA);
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
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void writeProjectFile(String relativePath, String content) {
        String path = PROJECT_PATH + "/" + relativePath;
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
