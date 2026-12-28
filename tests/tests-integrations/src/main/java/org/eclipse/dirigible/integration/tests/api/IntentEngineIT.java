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
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.data.structures.synchronizer.SchemasSynchronizer;
import org.eclipse.dirigible.components.ide.workspace.service.PublisherService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * End-to-end test for the intent editor services: {@code POST /services/ide/intent/parse} (the
 * editor's live diagram + validation feed) and {@code POST /services/ide/intent/generate} (model
 * files generated into the developer's workspace project, with the stale-output scrub).
 *
 * <p>
 * The intent is an authoring artifact like the {@code .edm} - there is no synchronizer and nothing
 * here touches the registry. Generation is exercised against the {@code admin} user's default
 * workspace, exactly as the editor's Generate button does it. HTTP-only - no Selenide, no Chrome,
 * no synchronization cycles.
 */
// One Dirigible boot for the whole class: each method cleans up after itself, so the per-method
// context reset inherited from IntegrationTest would only add ~10s of boot time per test.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Tag("slow")
class IntentEngineIT extends IntegrationTest {

    /**
     * A self-contained posting: an Order transitioning into POSTED (status 2) posts a Ledger with two
     * LedgerLine rows (debit + credit) determined by a PostingRule. Shared by the tests that vary the
     * created document's own lifecycle.
     */
    private static final String POSTING_YAML = """
            name: postingtest
            entities:
              - name: Account
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
              - name: OrderStatus
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: PostingRule
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: documentType, type: string }
                relations:
                  - { name: DebitAccount, kind: manyToOne, to: Account }
                  - { name: CreditAccount, kind: manyToOne, to: Account }
              - name: Order
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
              - name: Ledger
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: memo, type: string, length: 400 }
                relations:
                  - { name: Order, kind: manyToOne, to: Order }
              - name: LedgerLine
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: debit, type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Ledger, kind: manyToOne, to: Ledger, composition: true, required: true }
                  - { name: Account, kind: manyToOne, to: Account, required: true }
            postings:
              - name: orderLedger
                event: { onTransition: Order, when: "Status == 2" }
                creates: Ledger
                backReference: Order
                map: { memo: "Order {number}" }
                rule: { entity: PostingRule, match: { documentType: "Order" } }
                items:
                  - { Account: rule(debitAccount), debit: "Amount" }
                  - { Account: rule(creditAccount), credit: "Amount" }
            """;

    private static final String PROJECT = "intent-test";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String PARSE_URL = "/services/ide/intent/parse";
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    /**
     * The sibling project of the mutual cross-model pair (dirigible #6539). Its name IS the model alias
     * the source intent declares in {@code uses:} - that is how the owner's {@code .model} is located.
     */
    private static final String DEPENDENCY_PROJECT = "quotations";
    private static final String DEPENDENCY_PROJECT_PATH =
            IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + DEPENDENCY_PROJECT;
    /** A third project holding only a hand-written owner {@code .model} - see #7227's test. */
    private static final String OWNER_PROJECT = "partners";

    private static final String OWNER_PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + OWNER_PROJECT;

    private static final String DEPENDENCY_GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + DEPENDENCY_PROJECT + "&path=app.intent";
    /**
     * The generated -transitioned announcement, matched on the topic ARGUMENT of the targeted write it
     * rides (#7160). The code comments that explain the flip mention "-transitioned" as well, so
     * matching the bare word would find a comment and read as an announcement.
     */
    private static final String TRANSITIONED_PUBLISH = "-transitioned\");";
    private static final String AGENT_URL = "/services/ide/intent/agent";
    private static final String ASSIST_URL = "/services/ide/intent/assist";

    private static final String INTENT_YAML = """
            name: orders
            description: Order management with approval workflow
            version: 1
            # Data languages the app offers: the Harmonia Region & Language setting lists them and the
            # multilingual entities translate by the chosen one.
            languages: [en, bg]

            entities:
              - name: Country
                kind: setting
                multilingual: true
                description: ISO 3166-1 country reference data
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: name,    type: string,  required: true, length: 100 }
                  # An ISO alpha-2 code identifies exactly one country, which is what makes it legal
                  # as an arrival's business key (an inbound lookup refuses a non-unique `by`). Being
                  # that key is also why it is `translatable: false` (#6545): on a multilingual entity
                  # every string property would otherwise get a column in COUNTRY_LANG and be overlaid
                  # on every read, and the arrival's `by: code2` would stop resolving the moment a
                  # translation existed - silently, since the lookup simply finds nothing.
                  - { name: code2,   type: string,  length: 2, unique: true, translatable: false }

              - name: Customer
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: name,        type: string,  required: true, length: 200 }
                  - { name: active,      type: boolean, defaultValue: "true" }
                  - { name: creditLimit, type: decimal }
                  - { name: orderCount,  type: integer }
                  # The language this customer's documents are rendered in (drives the snapshot's languageFrom).
                  - { name: locale,      type: string,  length: 5 }
                relations:
                  - { name: country, kind: manyToOne, to: Country }
                  - { name: orders,  kind: oneToMany, to: Order }

              - name: Order
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: orderDate, type: date,    required: true }
                  - { name: total,     type: decimal }
                  # Depends-On auto-populate: copied from the chosen customer's creditLimit.
                  - { name: creditSnapshot, type: decimal, dependsOn: { relation: customer, valueFrom: creditLimit } }
                  # The observable trace of the effective-dated salesRep lookup (found/notFound/ambiguous).
                  - { name: repResolution, type: string, length: 20, readOnly: true }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer }
                  # Filled by the `resolves` lookup below, never typed in.
                  - { name: salesRep, kind: manyToOne, to: SalesRep }
                  # Depends-On cascade: narrowed to the chosen customer's country (filterBy defaults to the PK).
                  - { name: country,  kind: manyToOne, to: Country, dependsOn: { relation: customer, valueFrom: country } }
                  - { name: items,    kind: oneToMany, to: OrderItem }

              - name: OrderItem
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: integer, required: true }
                  # Header-mediated Depends-On: the line defaults from the DOCUMENT's customer.
                  - { name: creditSnapshot, type: decimal, dependsOn: { relation: order.customer, valueFrom: creditLimit } }
                relations:
                  - { name: order, kind: manyToOne, to: Order, composition: true }

              # function: Snapshot - the immutable, versioned copy generated at issue. Served by the
              # read-only files panel (per-version Open + Download); Print always renders live.
              # languageFrom: the customer decides which print-template language the copy is minted in.
              # fileName: a self-describing archive name instead of "Order 42 v1.pdf" - a date rendered
              # in an authored pattern and a one-hop relation read off the document's customer.
              - name: OrderCopy
                function: Snapshot
                languageFrom: customer.locale
                fileName: "{orderDate:yyyyMMdd}_{customer.name}"
                relations:
                  - { name: order, kind: manyToOne, to: Order, composition: true }

              # identity: the login a rep record maps to - what makes it addressable as a task assignee.
              - name: SalesRep
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: name,  type: string,  required: true, length: 200 }
                  # format: email is the preset over `pattern:` - the generated controller refuses a
                  # value of another shape, which is why the app-test manifest has to carry it.
                  - { name: email, type: string,  unique: true, length: 200, format: email }
                relations:
                  - { name: manager, kind: manyToOne, to: SalesRep }

              # The effective-dated register: who covered this customer between which dates.
              - name: CustomerAssignment
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: validFrom, type: date }
                  - { name: validTo,   type: date }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer }
                  - { name: salesRep, kind: manyToOne, to: SalesRep }

            processes:
              - name: OrderApproval
                trigger: { onCreate: Order }
                steps:
                  - name: managerReview
                    kind: userTask
                    args: { assignee: manager, form: ApproveOrder }
                  - name: bigOrder
                    kind: decision
                    args: { if: "customer.creditLimit > 10000", then: cfoReview, else: notifyCustomer }
                  # Resolver-path assignment: the order's own sales rep decides WHO reviews it - the
                  # rep's manager - resolved at task entry off the record, with `cfo` as the candidate
                  # group that keeps the task claimable when the walk resolves to nobody.
                  - name: cfoReview
                    kind: userTask
                    args: { assignee: { path: salesRep.manager, fallback: cfo }, form: ApproveOrder }
                  - name: cfoDecision
                    kind: decision
                    args: { if: "action == 'approve'", then: notifyCustomer, else: done }
                  - name: notifyCustomer
                    kind: serviceTask
                  - name: done
                    kind: end

            forms:
              - name: ApproveOrder
                forEntity: Order
                description: Approve or reject an order
                # customer.creditLimit is also used by the bigOrder decision (so its resolver moves
                # earlier, before this form); customer.name is referenced only here (form-only resolver).
                fields: [orderDate, total, customer.creditLimit, customer.name]
                actions: [approve, reject]

            reports:
              # chart: doughnut renders the aggregated rows as a circular chart beside the table -
              # its slices ARE the dimension values, so the page names them in the legend.
              - name: OrdersByCustomer
                source: Order
                dimensions: [customer]
                measures: ["count(*)", "sum(total)"]
                chart: doughnut
                # kind: count over an AGGREGATING report: one row per customer, so the tile sums the
                # count(*) column instead of counting rows, which would show the number of customers.
                widget: { kind: count, label: Orders, icon: shopping-cart, section: Sales }
              # month(field) buckets a date dimension into a sortable YYYYMM integer. The widget
              # turns the report into a dashboard KPI: one aggregate cell, the month pinned to now.
              - name: OrdersByMonth
                source: Order
                dimensions: ["month(orderDate)"]
                measures: ["count(*)", "sum(total)"]
                widget:
                  value: "sum(total)"
                  at: { "month(orderDate)": now }
                  label: Revenue (this month)
                  icon: banknote
                  section: Sales
              - name: BigOrderItems
                source: OrderItem
                description: Order items with quantity over one, with their order date
                dimensions: [order.orderDate, quantity]
                filter: "quantity > 1"
                widget: { kind: count, label: Big Order Items, icon: alert-triangle, section: Sales }
              # kind: balance - the accounting shape: opening/period/closing debit+credit totals per
              # dimension between the runtime fromDate/toDate parameters (declared on the .report).
              - name: OrderBalance
                kind: balance
                source: Order
                date: orderDate
                debit: total
                credit: creditSnapshot
                dimensions: [customer]
              # correspondence - the general ledger axis: the counter-side lines of the same document
              # become one more bucket, and each amount is allocated proportionally across them. The
              # document the lines share is the first hop of `date`.
              - name: OrderItemCorrespondence
                kind: balance
                source: OrderItem
                date: order.orderDate
                debit: quantity
                credit: creditSnapshot
                dimensions: [order]
                correspondence: order.orderDate
              # kind: statement - the statutory shape over the SAME signed ledger: instead of one row
              # per dimension value, a fixed line structure where each line is a formula over the
              # account codes, plus arithmetic over other lines. (The ledger here is the balance
              # report's; the country code stands in for the chart-of-accounts code.)
              - name: OrderStatement
                kind: statement
                source: Order
                date: orderDate
                debit: total
                credit: creditSnapshot
                account: country.code2
                lines:
                  - { code: A.I,  label: Alpine markets, accounts: "AL,AT", measure: closingNetDebit }
                  - { code: A.II, label: Other markets,  accounts: "B-Z",   measure: closingNetDebit }
                  - { code: A,    label: Total markets,  sum: [A.I, A.II] }
                  - { code: B,    label: Owed to markets, accounts: "A-Z",  measure: closingNetCredit }
                  - { code: C,    label: Net position,   sum: [A], less: [B] }

            # Custom dashboard widgets - developer-supplied content: a REST KPI (the url returns
            # {value, description?}) and an embedded page tile.
            widgets:
              - name: SystemHealth
                kind: kpi
                url: /services/js/orders/custom/health.js
                label: System Health
                icon: activity
                section: Today's work
                order: 0
              - name: SalesFunnel
                kind: page
                url: /services/web/orders/custom/funnel.html
                section: Sales
                order: 1
                size: full

            permissions:
              - { role: Sales,   description: Sales staff,   can: [Customer:read, Order:create] }
              - { role: Manager, description: Sales manager, can: [Order:approve] }

            seeds:
              - name: countries
                entity: Country
                rows:
                  - { id: 1, name: Afghanistan, code2: AF }
                  - { id: 2, name: Albania,     code2: AL }
              # Translations for the multilingual Country - land in ORDERS_COUNTRY_LANG.
              - name: countries-bg
                entity: Country
                language: bg
                rows:
                  - { id: 1, name: "Афганистан" }
                  - { id: 2, name: "Албания" }
              # Large data sets stay OUT of the intent: an authored CSV in a subfolder, referenced
              # by path - only the .csvim is generated.
              - name: countries-extra
                entity: Country
                file: data/countries-extra.csv

            notifications:
              - name: orderUpdated
                event: { onUpdate: Order }
                to: ops@example.com
                subject: "Order {id} for {customer.name}, total {total}"
                # {recordUrl} - the deep link to the record. The intent never spells a route: the
                # events template composes it from the entity + key the glue carries.
                body: "The order changed. Open it here: {recordUrl}"

            schedules:
              - name: staleOrders
                cron: "0 0 9 * * ?"
                entity: Order
                where:
                  # A moment RELATIVE to now (#6764) - "older than a week", which is what makes a
                  # staleness sweep a sweep. The offset resolves against the clock of the run that
                  # fires, and its shape must match the queried field's (a date takes a date-only
                  # amount).
                  - { field: orderDate, op: lt, value: "CURRENT_DATE-P7D" }
                notify:
                  to: ops@example.com
                  subject: "Stale order {id} for {customer.name}"
                  body: "This order is stale. Open it: {recordUrl} - your tasks: {inboxUrl}"

            integrations:
              - name: pushOrderToWarehouse
                event: { onCreate: Order }
                method: POST
                url: "@config:WAREHOUSE_URL"

              # A declared payload: the envelope this application sends, instead of the record as
              # stored. Literals, a minted key, the two context tokens, a configuration value, a field
              # and a one-hop relation walk - the whole vocabulary in one contract.
              - name: announceOrder
                event: { onCreate: Order }
                method: POST
                url: "@config:ANNOUNCE_URL"
                payload:
                  type: "order.placed"
                  version: 1
                  messageId: "{uuid}"
                  tenantId: "{tenant}"
                  placedBy: "{user}"
                  placedAt: "{now}"
                  source: "@config:APP_ID"
                  orderId: id
                  customer: customer.name

            inbound:
              - name: ingestOrder
                path: /ingest
                create: Order
              # Mapping on arrival (#6769): the payload is an ENVELOPE, so a gate decides whether this
              # app understands it and a map projects it onto the record - including the business key
              # that becomes a relation. The webhook above declares neither, so both shapes are proven
              # from one intent.
              - name: ingestPartnerOrder
                source: { queue: orders.partner }
                accept: { type: order.placed, version: 1 }
                create: Order
                map:
                  orderDate: placedOn
                  total:     amount
                  country:   { lookup: Country, by: code2, from: countryCode }

            rollups:
              - name: customerOrderCount
                entity: Order
                via: customer
                field: orderCount

            # Effective-dated register lookup: the rep who covered this customer on the order date.
            # Zero and more-than-one covering rows are distinct outcomes - neither fills the relation.
            resolves:
              - name: assignSalesRep
                event: { onCreate: Order }
                set: salesRep
                from: CustomerAssignment
                match: { customer: customer }
                between: { start: validFrom, end: validTo, value: orderDate }
                outcome: repResolution
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    /**
     * Removing the PUBLISHED copy of a project is half of this class's cleanup - see
     * {@link #removeProject()}.
     */
    @Autowired
    private PublisherService publisherService;

    /**
     * Reads a generated .schema back exactly as the runtime does, to assert what it creates from it.
     */
    @Autowired
    private SchemasSynchronizer schemasSynchronizer;

    @Test
    void parse_returns_the_full_model() {
        restAssuredExecutor.execute(() -> given().contentType("text/plain")
                                                 .body(INTENT_YAML)
                                                 .when()
                                                 .post(PARSE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("name", equalTo("orders"))
                                                 .body("entities", hasSize(7))
                                                 .body("entities.name", hasItems("Country", "Customer", "Order", "OrderItem"))
                                                 .body("processes", hasSize(1))
                                                 .body("processes[0].steps", hasSize(6))
                                                 .body("forms", hasSize(1))
                                                 .body("reports", hasSize(6))
                                                 .body("permissions", hasSize(2))
                                                 .body("seeds[0].rows", hasSize(2)));
    }

    @Test
    void agent_reports_when_not_configured() {
        // No DIRIGIBLE_INTENT_AI_API_KEY is set in the test environment, so the assistant is disabled
        // and the endpoint must say so (412) rather than attempting an upstream call. Network-free.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"yaml\":\"name: demo\",\"message\":\"add a field\",\"history\":[]}")
                                                 .when()
                                                 .post(AGENT_URL)
                                                 .then()
                                                 .statusCode(412));
    }

    @Test
    void agent_status_reports_whether_the_assistant_is_configured() {
        // The cheap counterpart of the 412 above: a client can ask whether the assistant is usable
        // BEFORE the user types, without spending an upstream model call to find out. No key is set
        // in the test environment, so it must answer 200 with configured=false. Network-free.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(AGENT_URL + "/status")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("configured", equalTo(false)));
    }

    @Test
    void assist_refuses_a_path_it_does_not_own() {
        // The Workbench assistant helps with the project's HAND-WRITTEN Java. A file under gen/ is the
        // template engine's output and is wiped on the next generation, so a proposal there could only
        // be lost - and a non-Java file is not its business at all. Both are refused before anything
        // else happens, so neither costs a workspace lookup or an upstream call.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(assistBody("gen/orders/data/OrderEntity.java"))
                                                 .when()
                                                 .post(ASSIST_URL)
                                                 .then()
                                                 .statusCode(400));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(assistBody("app.intent"))
                                                 .when()
                                                 .post(ASSIST_URL)
                                                 .then()
                                                 .statusCode(400));
    }

    @Test
    void assist_reports_when_not_configured() {
        // Same contract as the intent agent's 412: no DIRIGIBLE_INTENT_AI_API_KEY is set in the test
        // environment, so a well-formed request for a custom/ class must say the assistant is
        // unavailable rather than attempting an upstream call. Network-free.
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(assistBody("custom/OrderNumber.java"))
                                                 .when()
                                                 .post(ASSIST_URL)
                                                 .then()
                                                 .statusCode(412));
    }

    @Test
    void parse_reports_every_validation_issue_at_once() {
        String broken = """
                name: broken
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true }
                    relations:
                      - { name: country, kind: manyToOne, to: Nowhere }
                processes:
                  - name: Flow
                    steps:
                      - name: decide
                        kind: decision
                        args: { if: "x > 1", then: missingStep }
                """;
        restAssuredExecutor.execute(() -> given().contentType("text/plain")
                                                 .body(broken)
                                                 .when()
                                                 .post(PARSE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasSize(2))
                                                 .body("issues", hasItems(
                                                         "entity [Customer] relation [country] points to unknown entity [Nowhere]",
                                                         "process [Flow] decision [decide] `then` references unknown step [missingStep]")));
    }

    /**
     * A key the intent does not declare is dropped by the typed mapping without a sound, so the whole
     * pipeline used to report success over an authored promise that was simply absent (#6541). Both
     * shapes are refused: an invented key on a typed node, and a seed row key matching no field or
     * to-one relation - each naming the nearest declared name.
     */
    @Test
    void parse_rejects_an_unknown_key_and_an_unknown_seed_row_key() {
        String yaml = """
                name: contributions
                entities:
                  - name: Scheme
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Rate
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: percent, type: decimal }
                    relations:
                      - { name: Scheme, kind: manyToOne, to: Scheme, requird: true }
                seeds:
                  - name: rates
                    entity: Rate
                    rows:
                      - { id: 1, percent: 13.78, scheme: 1 }
                """;
        restAssuredExecutor.execute(() -> given().contentType("text/plain")
                                                 .body(yaml)
                                                 .when()
                                                 .post(PARSE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasItems(
                                                         "unknown key [requird] at [entities[Rate].relations[Scheme]] - did you mean [required]?",
                                                         "seed [rates] row references [scheme] which is not a field or a to-one relation of [Rate] - did you mean [Scheme]? (names are case-sensitive)")));
    }

    /**
     * The map-shaped half of the same rule (#6749): a step's {@code args:}, a process {@code trigger:}
     * and a glue {@code event:} binding have no typed class to reflect a key set off, so an invented
     * key, a mis-cased one, or one belonging to another step kind used to be accepted and read by
     * nothing - the BPMN emitted, the task created, only the behaviour missing.
     */
    @Test
    void parse_rejects_an_unknown_step_arg_and_an_unknown_trigger_key() {
        String yaml = """
                name: sales
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                forms:
                  - { name: ApproveInvoice, forEntity: Invoice, fields: [id], actions: [approve] }
                processes:
                  - name: InvoiceApproval
                    trigger: { onCreate: Invoice, businesskey: id }
                    steps:
                      - { name: approve, kind: userTask, args: { assigne: manager, form: ApproveInvoice, if: "1 == 1" } }
                      - { name: done, kind: end }
                """;
        restAssuredExecutor.execute(() -> given().contentType("text/plain")
                                                 .body(yaml)
                                                 .when()
                                                 .post(PARSE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasItems(
                                                         "process [InvoiceApproval] step [approve] declares unknown arg [assigne] - did you mean [assignee]?",
                                                         "process [InvoiceApproval] step [approve] declares arg [if] but is a userTask - if is a decision argument",
                                                         "unknown key [businesskey] at [processes[InvoiceApproval].trigger] - did you mean [businessKey]? (names are case-sensitive)")));
    }

    @Test
    void parse_rejects_a_trigger_to_an_unknown_entity() {
        String yaml = """
                name: badtrigger
                entities:
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                processes:
                  - name: Approve
                    trigger: { onCreate: Nowhere }
                    steps:
                      - { name: done, kind: end }
                """;
        restAssuredExecutor.execute(() -> given().contentType("text/plain")
                                                 .body(yaml)
                                                 .when()
                                                 .post(PARSE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasItem(
                                                         "process [Approve] trigger onCreate references unknown entity [Nowhere]")));
    }

    @Test
    void parse_rejects_a_non_integer_primary_key() {
        String yaml = """
                name: badpk
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: uuid, primaryKey: true, generated: true }
                """;
        restAssuredExecutor.execute(() -> given().contentType("text/plain")
                                                 .body(yaml)
                                                 .when()
                                                 .post(PARSE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasItem(
                                                         "entity [Customer] primary-key field [id] must be an integer type (integer/int/long) - identifiers are integer by convention, got [uuid]")));
    }

    @Test
    void parse_rejects_a_trigger_business_key_that_is_not_a_field() {
        String yaml = """
                name: orders
                entities:
                  - name: SalesOrder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                processes:
                  - name: Approve
                    trigger: { onCreate: SalesOrder, businessKey: nope }
                    steps:
                      - { name: done, kind: end }
                """;
        restAssuredExecutor.execute(() -> given().contentType("text/plain")
                                                 .body(yaml)
                                                 .when()
                                                 .post(PARSE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasItem(
                                                         "process [Approve] trigger businessKey [nope] is not a field of [SalesOrder]")));
    }

    @Test
    void generate_writes_all_model_files_into_the_workspace_project() {
        writeIntent(INTENT_YAML);

        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("project", equalTo(PROJECT))
                                                 .body("written",
                                                         hasItems("orders.edm", "orders.model", "OrderApproval.bpmn", "ApproveOrder.form",
                                                                 "OrdersByCustomer.report", "OrderBalance.report", "OrderStatement.report",
                                                                 "OrderStatementLines.view", "OrderItemCorrespondence.report",
                                                                 "OrderItemCorrespondenceCorrespondence.view", "orders.roles",
                                                                 "orders.glue", "countries.csvim", "countries.csv",
                                                                 "doc/Templates/Order/Print/en/standard.print", "orders.test"))
                                                 .body("scrubbed", hasSize(0))
                                                 // The model-to-code plan the editor replays: one entry per generated model with a
                                                 // recipe in .settings, naming the template + parameters.
                                                 .body("codeGenerations.path",
                                                         hasItems("orders.model", "orders.glue", "ApproveOrder.form",
                                                                 "OrdersByCustomer.report"))
                                                 .body("codeGenerations.find { it.path == 'orders.model' }.templateId",
                                                         equalTo("template-application-ui-harmonia-java/template/template.js"))
                                                 .body("codeGenerations.find { it.path == 'orders.model' }.parameters.dataSource",
                                                         equalTo("DefaultDB"))
                                                 // The report is generated server-side as Java (DAO + REST controller) with a Harmonia UI.
                                                 .body("codeGenerations.find { it.path == 'OrdersByCustomer.report' }.templateId", equalTo(
                                                         "template-application-ui-harmonia-java/template/template-report-file.js")));

        assertEdmAndModel();
        assertBpmn();
        assertForm();
        assertReport();
        assertRoles();
        assertSeeds();
        assertGlue();
        assertSettings();
        assertAppTestManifest();
        assertGenerationDescriptors();
    }

    @Test
    void glue_template_generates_the_trigger_and_resolver_handlers() {
        // Generate the models from the intent (orders.glue carries the triggers + resolvers)...
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        // ...then run the glue-code template against the .glue file through the real generation service -
        // this exercises the generateUtils.js "triggers" + "resolvers" collection cases end to end.
        generateFromModel("template-application-events-java/template/template.js", "orders.glue");

        String handler = codeOf("gen/events/orders/OrderApprovalTrigger.java");
        assertTrue(handler.contains("class OrderApprovalTrigger"),
                "the glue template should generate a handler class named after the process");
        assertTrue(handler.contains("implements MessageHandler, ProcessTrigger"),
                "the trigger should be a self-describing MessageHandler and the restart surface of its process (#7599)");
        // One start path for the event and the restart, a stamp that is distrusted when the engine
        // does not know the instance it names, and the restart's id converted to the key's type.
        assertTrue(handler.contains("private String startFor(OrderEntity entity)"), "the event path and the restart share startFor");
        assertTrue(handler.contains("if (Process.exists(stamped)) {"), "a stamp is trusted only while the engine knows its instance");
        assertTrue(handler.contains("public String restart(String id)"), "the trigger is restartable for one record");
        assertTrue(handler.contains("repository.findById(Integer.valueOf(id))"),
                "the restart converts the id it receives as text to the entity's integer key");
        assertTrue(handler.contains("return \"intent-test-Order-Order\""),
                "the handler should bind to the entity's event topic <project>-<perspective>-<entity> via destination()");
        assertTrue(handler.contains("Process.start(\"OrderApproval\""), "the handler should start the process");
        assertTrue(handler.contains("import gen.orders.data.order.OrderRepository"),
                "the handler should import the generated typed repository from its real (lowercased) Java package");
        // Must deserialize via the java.time-aware SDK helper, not a bare Gson (which throws
        // InaccessibleObjectException on LocalDate fields under JDK 17+).
        assertTrue(handler.contains("Json.parse(message,"), "the handler should parse the event with the SDK Json helper");
        assertFalse(handler.contains("new Gson()"), "the handler must not use a bare Gson (fails on java.time fields)");

        // The decision resolver (customer.creditLimit) is a JavaDelegate that loads Customer and sets
        // the variable the rewritten condition tests.
        String resolver = codeOf("gen/events/orders/ResolveOrderCustomerCreditLimit.java");
        assertTrue(resolver.contains("class ResolveOrderCustomerCreditLimit implements JavaDelegate"),
                "the resolver should be a Flowable JavaDelegate");
        assertTrue(resolver.contains("import gen.orders.data.customer.CustomerRepository"),
                "the resolver should load the target entity from its real (lowercased) Java package");
        // Clear-D: the process context holds only the trigger entity's id, so the resolver loads the
        // OWNER (Order) by that id and reads the FK off it, rather than reading the FK from a start-time
        // process variable.
        assertTrue(resolver.contains("execution.getVariable(\"Id\")"),
                "the resolver should read the trigger entity's id from the process variables (id-only context)");
        assertTrue(resolver.contains("owner.Customer"), "the resolver should read the FK off the owner entity it loaded by id");
        assertTrue(resolver.contains("execution.setVariable(\"customer_creditLimit\""), "the resolver should set the resolved variable");
        assertTrue(resolver.contains("entity.CreditLimit"), "the resolver should read the target field");

        // The form-only relation.field (customer.name on the ApproveOrder form) produces its own resolver
        // even though no decision references it - the user-task form is a resolver trigger in its own
        // right.
        String formResolver = codeOf("gen/events/orders/ResolveOrderCustomerName.java");
        assertTrue(formResolver.contains("class ResolveOrderCustomerName implements JavaDelegate"),
                "a relation.field referenced only by a user-task form should still generate a resolver");
        assertTrue(formResolver.contains("execution.setVariable(\"customer_name\"") && formResolver.contains("entity.Name"),
                "the form resolver should publish the related field as the customer_name variable the form control binds to");

        // The resolver-path assignee (cfoReview -> salesRep.manager): a JavaDelegate that walks the
        // order's relations to the reviewing person and publishes their login for the task to bind to.
        String assignee = codeOf("gen/events/orders/ResolveOrderApprovalCfoReviewAssignee.java");
        assertTrue(assignee.contains("class ResolveOrderApprovalCfoReviewAssignee implements JavaDelegate"),
                "the assignee resolver should be a Flowable JavaDelegate");
        // Published FIRST, on every path out: the task's assignee expression reads it at task creation
        // and an absent variable is an expression error, while a null one just leaves the candidate group.
        assertTrue(assignee.contains("execution.setVariable(\"__assignee_cfoReview\", null)"),
                "the assignee resolver should publish a null variable before walking, so the expression always resolves");
        assertTrue(assignee.contains("owner.SalesRep"), "the walk should start at the FK of the trigger record's first relation");
        assertTrue(assignee.contains("hop0.Manager"), "the walk should follow the intermediate hop's FK to the next one");
        assertTrue(assignee.contains("hop1.Email"), "the login should be read off the identity property of the LAST hop");
        assertTrue(
                assignee.contains("import gen.orders.data.order.OrderRepository")
                        && assignee.contains("gen.orders.data.salesrep.SalesRepRepository"),
                "the resolver should load the owner and each hop from their real (lowercased) Java packages");

        // The notification (onUpdate: Order) is a self-describing @Component MessageHandler that sends mail
        // when an Order is updated -
        // exercises the generateUtils.js "notifications" collection case end to end.
        String notification = codeOf("gen/events/orders/OrderUpdatedNotification.java");
        assertTrue(notification.contains("class OrderUpdatedNotification implements MessageHandler"),
                "the notification should be a message-handling listener (PascalCased class name)");
        assertTrue(notification.contains("@Component") && notification.contains("return \"intent-test-Order-Order-updated\""),
                "an onUpdate notification (self-describing @Component MessageHandler) should bind the entity's -updated topic via destination()");
        assertTrue(notification.contains("Mail.sendAsApplication("), "the notification should send via the SDK Mail API");
        assertTrue(notification.contains("String to = \"ops@example.com\""), "a literal recipient should be emitted as a literal");
        assertTrue(notification.contains("import gen.orders.data.order.OrderEntity"),
                "the notification should import the event entity from its real (lowercased) Java package");
        // The subject references a one-hop relation.field ({customer.name}), so the listener loads the
        // related Customer by FK id and the subject reads its field - the same one-hop mechanism as the
        // decision resolvers.
        assertTrue(
                notification.contains("import gen.orders.data.customer.CustomerEntity")
                        && notification.contains("import gen.orders.data.customer.CustomerRepository"),
                "the notification should import the related entity + repository it loads");
        assertTrue(
                notification.contains(
                        "CustomerEntity customer = entity.Customer == null ? null : new CustomerRepository().findById(entity.Customer)"),
                "the listener should load the one-hop related entity by FK id");
        assertTrue(
                notification.contains("\"Order {id} for {customer.name}, total {total}\", \"id\", entity.Id, \"customer.name\","
                        + " (customer == null ? null : customer.Name)"),
                "the subject should interpolate the relation.field against the loaded related entity: " + notification);
        // #8787: the subject is the catalog's, resolved in the delivery language - the application's here,
        // the block declaring none.
        assertTrue(notification.contains("MailTexts.text(language, \"intent-test:orders-model.mail.notifications."),
                "the subject should be resolved through the model catalog: " + notification);
        assertTrue(notification.contains("String language = org.eclipse.dirigible.sdk.print.Print.defaultLanguage();"),
                "a notice declaring no language is delivered in the application's: " + notification);
        // {recordUrl}: the ROUTE is the template's knowledge, the entity + key the intent's. What the
        // intent emits is the bare identifier; the local composed here is what makes the link work, and
        // is the whole point of the token over hand-typing a path after {appUrl}.
        assertTrue(
                notification.contains("String recordUrl = Configurations.appBaseUrl()")
                        && notification.contains("\"/services/web/intent-test/gen/orders/index.html#/Order/\" + entity.Id"),
                "the notification should declare the recordUrl local composed from the project, gen folder, entity and key");
        assertTrue(notification.contains("\"recordUrl\", recordUrl)"), "the body should read the declared link local, not an entity field");
        assertFalse(notification.contains("entity.RecordUrl"),
                "recordUrl is reserved - it must never fall through to a (non-existent) entity property");
        assertFalse(notification.contains("String inboxUrl"),
                "a link the message never references must not be declared - no dead local in generated code");

        // The schedule is a self-describing @Component JobHandler (cron()) that queries via a typed
        // Criteria and notifies per row.
        String job = codeOf("gen/events/orders/StaleOrdersJob.java");
        assertTrue(
                job.contains("@Component") && job.contains("class StaleOrdersJob implements JobHandler")
                        && job.contains("return \"0 0 9 * * ?\""),
                "the schedule should generate a self-describing @Component JobHandler whose cron() returns the expression");
        assertTrue(
                job.contains("new OrderRepository().findAll(Criteria.create()"
                        + ".lt(\"OrderDate\", java.time.LocalDate.now().minus(java.time.Period.parse(\"P7D\"))))"),
                "the job should query the entity with a typed Criteria built from the where clause, the relative moment resolved"
                        + " against the run's clock rather than baked in at generation");
        assertTrue(job.contains("for (OrderEntity entity : rows)"), "the job should iterate the matching rows");
        assertTrue(
                job.contains(
                        "CustomerEntity customer = entity.Customer == null ? null : new CustomerRepository().findById(entity.Customer)"),
                "the per-row notify should load the one-hop related entity");
        assertTrue(job.contains("Mail.sendAsApplication("), "the job should notify per row via the SDK Mail API");
        // Both links at the second call site: the per-row record link and the Inbox link, each declared
        // only because the body names it.
        assertTrue(job.contains("\"/services/web/intent-test/gen/orders/index.html#/Order/\" + entity.Id"),
                "the job should compose the per-row record link from the queried entity and its key");
        assertTrue(job.contains("\"/services/web/intent-test/gen/orders/index.html#/inbox\""),
                "the job should compose the Inbox link from the same base");
        assertTrue(job.contains("\"recordUrl\", recordUrl") && job.contains("\"inboxUrl\", inboxUrl"),
                "the body should read both declared link locals");

        // The integration is a self-describing @Component MessageHandler that forwards the entity JSON to
        // an external endpoint.
        String integration = codeOf("gen/events/orders/PushOrderToWarehouseIntegration.java");
        assertTrue(integration.contains("class PushOrderToWarehouseIntegration implements MessageHandler"),
                "the integration should be a message-handling listener");
        assertTrue(integration.contains("@Component") && integration.contains("return \"intent-test-Order-Order\""),
                "an onCreate integration (self-describing @Component MessageHandler) should bind the entity's base topic via destination()");
        assertTrue(integration.contains("String url = Configurations.get(\"WAREHOUSE_URL\")"),
                "an @config: URL should resolve through the configuration at run time");
        assertTrue(
                integration.contains("HttpClient.post(url, Json.stringify(options))") && integration.contains("String body = message;")
                        && integration.contains("options.put(\"text\", body)"),
                "a POST integration without a declared payload should forward the entity JSON as the request body");

        // A declared payload replaces that raw record with the envelope the intent spells out - every
        // value form in one generated method, so a contract is expressible without a hand-written
        // publisher (and adding an entity column no longer changes what the outside world receives).
        String announce = codeOf("gen/events/orders/AnnounceOrderIntegration.java");
        assertTrue(announce.contains("OrderEntity entity = Json.parse(message, OrderEntity.class)"),
                "a payload-bearing integration should read the record the values resolve against");
        assertTrue(
                announce.contains(
                        "CustomerEntity customer = entity.Customer == null ? null : new CustomerRepository().findById(entity.Customer)"),
                "a one-hop value should load the related record once, exactly as a notification does");
        assertTrue(announce.contains("payload.put(\"type\", \"order.placed\")") && announce.contains("payload.put(\"version\", 1)"),
                "literals should land verbatim: " + announce);
        assertTrue(
                announce.contains("payload.put(\"messageId\", java.util.UUID.randomUUID().toString())")
                        && announce.contains("payload.put(\"placedAt\", java.time.Instant.now().toString())")
                        && announce.contains("payload.put(\"tenantId\", org.eclipse.dirigible.sdk.core.Tenant.getId())")
                        && announce.contains("payload.put(\"placedBy\", org.eclipse.dirigible.sdk.security.User.getName())"),
                "the four context tokens should each resolve to their run-time source");
        assertTrue(announce.contains("payload.put(\"source\", Configurations.get(\"APP_ID\"))"),
                "an @config: value should resolve through the configuration, as the URL does");
        assertTrue(
                announce.contains("payload.put(\"orderId\", entity.Id)")
                        && announce.contains("payload.put(\"customer\", (customer == null ? null : customer.Name))"),
                "a field and a one-hop relation.field should read the record and the loaded relation");
        assertTrue(announce.contains("String body = Json.stringify(payload)") && announce.contains("options.put(\"text\", body)"),
                "the declared payload, not the record, should be the request body");
        assertTrue(
                onlyIndexOf(announce, "payload.put(\"type\"") < onlyIndexOf(announce, "payload.put(\"version\"")
                        && onlyIndexOf(announce, "payload.put(\"version\"") < onlyIndexOf(announce, "payload.put(\"messageId\""),
                "the envelope should keep the order it was authored in");

        // The inbound webhook is a @Controller that ingests a posted JSON payload as the entity.
        String webhook = codeOf("gen/events/orders/IngestOrderWebhook.java");
        assertTrue(webhook.contains("@Controller") && webhook.contains("class IngestOrderWebhook"),
                "the inbound webhook should be a @Controller");
        assertTrue(webhook.contains("@Post(\"/ingest\")"), "the webhook should expose the declared path");
        // The body is BOUND, not parsed out of a String: the platform reads the request straight into
        // the declared parameter type, so `@Body String` could only ever accept a JSON *string* and
        // answered 400 to the object every real sender posts. Nothing exercised the endpoint until
        // #6769 came to use it, which is exactly how it stayed broken - hence the assertion on the
        // parameter type, not merely on the save.
        assertTrue(
                webhook.contains("public String ingest(@Body OrderEntity entity)")
                        && webhook.contains("new OrderRepository().save(entity)"),
                "the webhook should bind the posted JSON as the entity and save it through the repository");
        assertTrue(webhook.contains("Response.setContentType(\"application/json\")"),
                "the webhook answers JSON, so it must declare it - a caller should not have to guess");
        assertFalse(webhook.contains("envelope"),
                "an arrival declaring no accept/map must generate exactly what it always did - the payload IS the record");

        // Mapping on arrival (#6769): the same ingest, read as an envelope. The gate, the typed
        // projection and the business-key lookup are all pre-rendered by the intent layer, so this is
        // the outermost place they can be checked short of running them.
        String mapped = contentOf("gen/events/orders/IngestPartnerOrderConsumer.java");
        assertTrue(mapped.contains("java.util.Map<?, ?> envelope = Json.parse(message, java.util.Map.class)"),
                "a mapped arrival reads the payload as an envelope, not as the entity");
        assertTrue(
                mapped.contains("\"order.placed\".equals(envelope.get(\"type\"))")
                        && mapped.contains("((Number) envelope.get(\"version\")).doubleValue() == 1"),
                "the accept gate compares a string by equals and a number as a double - every number in a parsed envelope is one");
        assertTrue(mapped.contains("does not match accept") && mapped.contains("acknowledged and ignored"),
                "a message this app does not understand is acknowledged and ignored with a warning, never failed into redelivery");
        // The conversions are the field's own, off the envelope's untyped value.
        assertTrue(
                mapped.contains("entity.OrderDate = org.eclipse.dirigible.sdk.utils.LenientJavaTime.parseLocalDate(String.valueOf(raw))"),
                "a date field converts through the lenient parser");
        assertTrue(mapped.contains("entity.Total = new java.math.BigDecimal(String.valueOf(raw))"),
                "a decimal field converts through BigDecimal - the envelope's numbers are Doubles");
        // The lookup: a setting entity's repository lives under the shared Settings perspective, so a
        // settings-unaware resolution would import a package that does not exist.
        assertTrue(
                mapped.contains("new gen.orders.data.settings.CountryRepository()")
                        && mapped.contains(".eq(\"Code2\", String.valueOf(lookupCountryKey))"),
                "the lookup queries the target's unique field through its own repository");
        assertTrue(mapped.contains("entity.Country = lookupCountryMatches.get(0).Id"),
                "what the record stores is the looked-up row's primary key");
        assertTrue(mapped.contains("no unique Country matches") && mapped.contains("NOT ingested"),
                "a lookup that resolves to no single row rejects the arrival instead of storing a null relation");

        // Rollups: two self-describing @Component MessageHandlers (child create/delete) that recompute the
        // parent counter via Criteria.
        // Together with the assertions above, this proves the full declarative-glue catalog - triggers,
        // resolvers, notifications, schedules, integrations, inbound webhooks and rollups - is generated
        // from a single app.intent.
        String rollupCreate = codeOf("gen/events/orders/OrderCustomerRollupOnCreate.java");
        assertTrue(
                rollupCreate.contains("@Component") && rollupCreate.contains("return \"intent-test-Order-Order\"")
                        && rollupCreate.contains(
                                "new OrderRepository().totals(Criteria.create().eq(\"Customer\", entity.Customer), java.util.List.of())")
                        && rollupCreate.contains("int count = (int) totals.count();") && rollupCreate.contains("parent.OrderCount = count"),
                "the rollup create-listener should recompute the parent count via Criteria");
        assertTrue(codeOf("gen/events/orders/OrderCustomerRollupOnDelete.java").contains("intent-test-Order-Order-deleted"),
                "the rollup delete-listener should bind the child's -deleted topic");

        // The print feeder (Order is a document master via the OrderItem composition child): a @Controller
        // that loads the document + its related graph through the repositories and returns the nested
        // { document, items } payload the .print template binds - exercises the generateUtils.js
        // "printFeeders" collection case end to end. This class IS the audit of what a print receives.
        assertTrue(contentOf("orders.glue").contains("\"printFeeders\""), "the glue should carry a printFeeders collection");
        String feeder = codeOf("gen/events/orders/OrderPrintFeeder.java");
        assertTrue(feeder.contains("@Controller") && feeder.contains("class OrderPrintFeeder") && feeder.contains("@Get(\"/{id}\")"),
                "the feeder should be a @Controller exposing GET /{id}");
        assertTrue(feeder.contains("new gen.orders.data.order.OrderRepository().findById(id)"),
                "the feeder should load the document master through its generated repository");
        assertTrue(feeder.contains("document.put(\"Total\", root.Total)"), "the feeder should project the master's own fields");
        // A same-model relation (customer) is materialised as a nested object with __label so a bare
        // {{document.Customer}} still renders the label while {{document.Customer.<Field>}} descends.
        assertTrue(
                feeder.contains("new gen.orders.data.customer.CustomerRepository().findById(root.Customer)")
                        && feeder.contains("customerMap.put(\"__label\""),
                "the feeder should load a to-one relation and carry its label under __label");
        assertTrue(feeder.contains("document.put(\"Customer\", customerMap)"), "the relation node should be attached to the document map");
        assertTrue(feeder.contains("new gen.orders.data.order.OrderItemRepository().findAll(Criteria.create().eq(\"Order\", id))"),
                "the feeder should load the line items by the composition FK");
        assertTrue(feeder.contains("return Json.stringify(payload)"), "the feeder should return the { document, items } payload as JSON");

        // The effective-dated register lookup: a self-describing @Component MessageHandler that queries
        // the register by the match keys, keeps only the rows whose period covers the order date, and
        // treats found / notFound / ambiguous as three distinct outcomes.
        String lookup = codeOf("gen/events/orders/AssignSalesRepResolve.java");
        assertTrue(
                lookup.contains("@Component") && lookup.contains("class AssignSalesRepResolve implements MessageHandler")
                        && lookup.contains("return \"intent-test-Order-Order\""),
                "the lookup should be a @Component MessageHandler bound to the record's create topic");
        // Every operand is hoisted into a local before it is null-tested and bound, so a path is walked
        // once; a bare property - which is what this lookup declares - hoists the record's own column.
        assertTrue(lookup.contains("Object key0 = entity.Customer;"), "the match key should be hoisted into a local");
        assertTrue(lookup.contains("new CustomerAssignmentRepository().findAll(Criteria.create().eq(\"Customer\", key0))"),
                "the lookup should query the register with a typed Criteria built from the match keys");
        assertTrue(
                lookup.contains("Object on = entity.OrderDate;") && lookup.contains("Long at = millis(on)")
                        && lookup.contains("Long from = millis(row.ValidFrom)") && lookup.contains("Long to = endExclusive(row.ValidTo)"),
                "the lookup should compare the record's date against both period bounds");
        assertTrue(lookup.contains("if (entity.SalesRep != null)"),
                "an already-resolved record should be skipped, so a manual correction is never overwritten");
        assertTrue(
                lookup.contains("stamp(entity, \"found\", resolved)") && lookup.contains("\"notFound\"")
                        && lookup.contains("\"ambiguous\""),
                "all three outcomes should be generated - an ambiguous register is never resolved by picking one");
        // The RESULT - the relation and the trace - is one targeted update. The routing status is a
        // second one; this lookup declares none, so resolve_writes_the_result_before_the_routing_status
        // covers that half.
        assertTrue(
                lookup.contains("values.put(\"SalesRep\", resolved)") && lookup.contains("values.put(\"RepResolution\", outcome)")
                        && lookup.contains("repository.updateProperties(id, values)"),
                "the resolved relation and the outcome trace should be written in ONE targeted update");
    }

    /**
     * A register lookup narrows the register with a constant predicate ({@code where:}).
     *
     * <p>
     * Without it a register's own history poisons its lookups: {@code match:} can only bind a register
     * column to a column of the RECORD, so a superseded row keeps covering its old period and a lookup
     * with exactly one right answer reports {@code ambiguous} and routes to a human. The fixture is
     * that register - a CANCELLED assignment beside the ACTIVE one over the same dates - and the two
     * nomenclatures are numbered differently on purpose, so a symbol resolved against the record's
     * lifecycle instead of the register's could not pass as the right id.
     */
    @Test
    void a_register_lookup_filters_the_register_with_a_constant_predicate() {
        writeIntent("""
                name: fines
                entities:
                  - name: FineStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: AssignmentStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Vehicle
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: plate, type: string, length: 20 }
                  - name: Driver
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 100 }
                  - name: VehicleAssignment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: validFrom, type: date }
                      - { name: validTo, type: date }
                      - { name: kind, type: string, length: 20 }
                    relations:
                      - { name: vehicle, kind: manyToOne, to: Vehicle }
                      - { name: driver, kind: manyToOne, to: Driver }
                      - { name: status, kind: manyToOne, to: AssignmentStatus, function: EntityStatus, init: 7 }
                  - name: Fine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: violationAt, type: timestamp }
                      - { name: resolution, type: string, readOnly: true, length: 40 }
                    relations:
                      - { name: vehicle, kind: manyToOne, to: Vehicle }
                      - { name: driver, kind: manyToOne, to: Driver }
                      - { name: status, kind: manyToOne, to: FineStatus, function: EntityStatus, init: 1 }
                seeds:
                  - name: fineStatuses
                    entity: FineStatus
                    rows:
                      - { id: 1, name: NEW }
                      - { id: 2, name: ACTIVE }
                  - name: assignmentStatuses
                    entity: AssignmentStatus
                    rows:
                      - { id: 7, name: ACTIVE }
                      - { id: 8, name: CANCELLED }
                resolves:
                  - name: identifyDriver
                    event: { onCreate: Fine }
                    set: driver
                    from: VehicleAssignment
                    match: { vehicle: vehicle }
                    where: { status: ACTIVE, kind: PRIMARY }
                    between: { start: validFrom, end: validTo, value: violationAt }
                    outcome: resolution
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "fines.glue");

        String lookup = contentOf("gen/events/fines/IdentifyDriverResolve.java");
        // The filters are chained onto the SAME Criteria as the match keys, so they narrow the query
        // rather than being applied after the period comparison. The match key rides its hoisted local
        // (the operand is read once, whether it is a column of the record or a path off it).
        assertTrue(lookup.contains("Object key0 = entity.Vehicle;"), "the match key must be hoisted, got: " + lookup);
        assertTrue(lookup.contains(
                "new VehicleAssignmentRepository().findAll(Criteria.create().eq(\"Vehicle\", key0).eq(\"Status\", 7).eq(\"Kind\", \"PRIMARY\"))"),
                "the register filter must be ANDed into the lookup's Criteria, got: " + lookup);
        // 7 is the REGISTER's ACTIVE; the record's own nomenclature seeds ACTIVE as 2.
        assertFalse(lookup.contains("eq(\"Status\", 2)"),
                "a symbolic register filter must resolve on the register's nomenclature, not the record's");
        assertTrue(lookup.contains("filtered to [Status = 7, Kind = \"PRIMARY\"]"),
                "the handler should name the filter it applied, so a too-narrow one is diagnosable");
    }

    @Test
    void resolve_writes_the_result_before_the_routing_status() {
        // A lookup that also ROUTES by status. The three values it decides are semantically independent,
        // and the DAO runs the lifecycle and checks gates against the post-write row BEFORE persisting -
        // so batching them meant a rejected status move discarded the resolved relation and the outcome
        // trace with it: the work was done, the answer was right, and all of it was thrown away.
        String yaml = """
                name: fines
                entities:
                  - name: FineStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Vehicle
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: plate, type: string }
                  - name: Driver
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: VehicleAssignment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: validFrom, type: date }
                    relations:
                      - { name: vehicle, kind: manyToOne, to: Vehicle }
                      - { name: driver, kind: manyToOne, to: Driver }
                  - name: Fine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: violationAt, type: timestamp }
                      - { name: resolution, type: string, readOnly: true }
                    relations:
                      - { name: vehicle, kind: manyToOne, to: Vehicle }
                      - { name: driver, kind: manyToOne, to: Driver }
                      - { name: status, kind: manyToOne, to: FineStatus, function: EntityStatus, init: 1 }
                seeds:
                  - name: fineStatuses
                    entity: FineStatus
                    rows:
                      - { id: 1, name: NEW }
                      - { id: 2, name: IDENTIFIED }
                resolves:
                  - name: identifyDriver
                    event: { onCreate: Fine }
                    set: driver
                    from: VehicleAssignment
                    match: { vehicle: vehicle }
                    between: { start: validFrom, value: violationAt }
                    outcome: resolution
                    found: { setStatus: IDENTIFIED }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "fines.glue");
        String lookup = codeOf("gen/events/fines/IdentifyDriverResolve.java");

        // The result goes out on its own, and the status is NOT in that batch. The routing write hands
        // its "-transitioned" topic to the write itself, so the flip and its announcement commit
        // together through the outbox - never a bare publish beside the write.
        int result = onlyIndexOf(lookup, "repository.updateProperties(id, values)");
        int routing = onlyIndexOf(lookup, "repository.updateAuthored(id, java.util.Map.of(\"Status\", status)");
        assertTrue(result < routing, "the resolved relation and the trace must be persisted BEFORE the routing status is attempted");
        assertTrue(lookup.contains("-Fine-Fine-transitioned\");"), "the routing write must carry the -transitioned topic into the outbox");
        assertFalse(lookup.contains("Producer.sendToTopic"),
                "the lookup must not publish beside its writes - a broker outage would lose the announcement");
        assertFalse(lookup.contains("values.put(\"Status\", status)"),
                "the status must NOT ride in the same map - a rejected move would take the relation and the trace with it");

        // A status the record cannot take is recorded, not thrown: retrying cannot help, and the record
        // itself must carry the evidence or a routed-but-rejected record reads as fully processed.
        assertTrue(lookup.contains("catch (org.eclipse.dirigible.sdk.db.ValidationException rejected)"),
                "the routing write should catch the lifecycle/checks rejection the DAO raises");
        assertTrue(lookup.contains("repository.updateProperty(id, \"Resolution\", outcome + \"-notRouted\")"),
                "a rejected route should amend the trace so the record shows what happened");
        assertTrue(lookup.contains("could not be routed to status"), "a rejected route should also be logged");
    }

    @Test
    void resolve_prices_a_line_from_the_header_and_copies_the_found_scalar() {
        // The case dirigible #6712 named and could not express (#7025): an invoice LINE priced from the
        // price list its HEADER's customer carries, valid on the HEADER's date, with the price itself -
        // a scalar of the covering row - written onto the line. Neither operand is a column of the
        // line, and the value needed is not the relation the row points at, so before paths and
        // `copy:` the only way to get either was `dependsOn`, which is a UI-time copy: a REST create, a
        // `generates:` create-from or a schedule fan-out never runs it, and those lines stayed unpriced
        // while the interactive path looked correct.
        writeIntent("""
                name: billing
                entities:
                  - name: PriceList
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: priceList, kind: manyToOne, to: PriceList }
                  - name: PriceListItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: price, type: decimal }
                      - { name: validFrom, type: date }
                      - { name: validTo, type: date }
                    relations:
                      - { name: priceList, kind: manyToOne, to: PriceList }
                      - { name: product, kind: manyToOne, to: Product }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: issuedOn, type: date }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                  - name: SalesInvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: price, type: decimal }
                    relations:
                      - { name: salesInvoice, kind: manyToOne, to: SalesInvoice, composition: true }
                      - { name: product, kind: manyToOne, to: Product }
                      - { name: priceListItem, kind: manyToOne, to: PriceListItem }
                resolves:
                  - name: priceFromList
                    event: { onCreate: SalesInvoiceItem }
                    set: priceListItem
                    from: PriceListItem
                    match:
                      product: product
                      priceList: salesInvoice.customer.priceList
                    between: { start: validFrom, end: validTo, value: salesInvoice.issuedOn }
                    copy: { price: price }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "billing.glue");
        String lookup = codeOf("gen/events/billing/PriceFromListResolve.java");

        // Both hops are loaded, in order, each through the generated repository and each null-guarded -
        // and the header is loaded ONCE although two operands read through it.
        assertTrue(
                lookup.contains("Object hop0Fk = entity.SalesInvoice;\n"
                        + "        gen.billing.data.salesinvoice.SalesInvoiceEntity hop0 = hop0Fk == null ? null"
                        + " : new gen.billing.data.salesinvoice.SalesInvoiceRepository().findById(hop0Fk);"),
                "the first hop must load the header off the line's own FK, got: " + lookup);
        // The second hop's FK is read off the FIRST hop's local, null-guarded - the walk never
        // dereferences a link that is not there.
        assertTrue(lookup.contains("Object hop1Fk = (hop0 == null ? null : hop0.Customer);"),
                "the second hop must read its FK off the first hop's local, null-guarded, got: " + lookup);
        assertEquals(1, occurrencesOf(lookup, "SalesInvoiceRepository().findById"),
                "two operands through the same header must share ONE load");

        // The operands are hoisted, so a path is walked once and the same value is null-tested and bound.
        assertTrue(lookup.contains("Object key1 = (hop1 == null ? null : hop1.PriceList);"),
                "the header path must be hoisted into the match local, got: " + lookup);
        assertTrue(lookup.contains("Object on = (hop0 == null ? null : hop0.IssuedOn);"),
                "the period date must be read off the header, got: " + lookup);
        assertTrue(lookup.contains("findAll(Criteria.create().eq(\"Product\", key0).eq(\"PriceList\", key1))"),
                "the register query must bind the hoisted operands, got: " + lookup);
        assertTrue(lookup.contains("if (at != null && key0 != null && key1 != null)"),
                "an unresolvable path must leave the operand null and skip the query, got: " + lookup);

        // set: points at the REGISTER itself - a value-bearing register, where the row IS what the line
        // links to - so the resolved value is the covering row's own key.
        assertTrue(lookup.contains("Integer resolved = covered.Id;"),
                "a lookup whose set: is the register must resolve to the covering row's own key, got: " + lookup);

        // The copy is NOT this handler's (#7911): the line's repository fills the price on the write
        // itself, before the line's calculated fields read it - IntentResolveCopyOnWriteIT runs that.
        assertFalse(lookup.contains("\"Price\""), "the handler must not write the copied price, got: " + lookup);
    }

    @Test
    void set_field_glue_sets_entity_status_on_approve_reject_branches() {
        // A MemberApproval process whose approve/reject decision routes to two setField service tasks:
        // approve -> status ACTIVE, reject -> status REJECTED. `next: done` on the activate branch makes
        // both branches converge on `done` instead of activate falling through into reject. The form
        // completes the task with the chosen action as a process variable the decision tests.
        String yaml = """
                name: members
                entities:
                  - name: Member
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: name,   type: string,  required: true, length: 100 }
                      - { name: status, type: string,  length: 20, defaultValue: "PENDING" }
                processes:
                  - name: MemberApproval
                    trigger: { onCreate: Member }
                    steps:
                      - { name: librarianReview, kind: userTask, args: { assignee: librarian, form: ApproveMember } }
                      - name: approved
                        kind: decision
                        args: { if: "action == 'approve'", then: activate, else: reject }
                      - { name: activate, kind: serviceTask, args: { setField: status, value: ACTIVE,   next: done } }
                      - { name: reject,   kind: serviceTask, args: { setField: status, value: REJECTED } }
                      - { name: done, kind: end }
                forms:
                  - { name: ApproveMember, forEntity: Member, fields: [name, status], actions: [approve, reject] }
                permissions:
                  - { role: Librarian, can: [Member:approve] }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        // BPMN: each setField serviceTask binds the generated JavaDelegate (NOT a custom/ stub), the
        // decision routes to both branches, and `next: done` makes activate skip past reject to the end.
        String bpmn = contentOf("MemberApproval.bpmn");
        assertTrue(bpmn.contains("<serviceTask id=\"activate\"") && bpmn.contains("gen.events.members.MemberApprovalActivate"),
                "the activate setField step should bind the generated JavaDelegate handler");
        assertTrue(bpmn.contains("<serviceTask id=\"reject\"") && bpmn.contains("gen.events.members.MemberApprovalReject"),
                "the reject setField step should bind its own generated handler");
        assertFalse(bpmn.contains("custom.Activate") || bpmn.contains("custom.Reject"),
                "a setField service task must not scaffold a custom/ stub");
        assertTrue(bpmn.contains("id=\"flow_approved_then\" sourceRef=\"approved\" targetRef=\"activate\""),
                "approve branch should route to the activate setter");
        assertTrue(bpmn.contains("id=\"flow_approved_default\" sourceRef=\"approved\" targetRef=\"reject\""),
                "reject branch should be the gateway default");
        assertTrue(bpmn.contains("sourceRef=\"activate\" targetRef=\"end\"") && bpmn.contains("sourceRef=\"reject\" targetRef=\"end\""),
                "both branches should converge on the end via `next` (activate must not fall through into reject)");
        assertTrue(bpmn.contains("${action == 'approve'}"), "the decision should test the form action variable");

        // Glue: a `setters` collection, one entry per setField step, carrying the field + literal value.
        String glue = contentOf("members.glue");
        assertTrue(glue.contains("\"setters\""), "the glue should carry a setters collection");
        assertTrue(
                glue.contains("\"className\": \"MemberApprovalActivate\"") && glue.contains("\"field\": \"Status\"")
                        && glue.contains("\"value\": \"ACTIVE\"") && glue.contains("\"keyProperty\": \"Id\""),
                "the activate setter should set the PascalCase field to its literal, loading by the PK property");
        assertTrue(glue.contains("\"className\": \"MemberApprovalReject\"") && glue.contains("\"value\": \"REJECTED\""),
                "the reject setter should carry its own value");

        // Run the glue-code template: each setter becomes a JavaDelegate that persists the field via
        // the TARGETED single-column updateProperty (only that column is in the UPDATE statement, so a
        // concurrent write to another column cannot be reverted), WITHOUT re-publishing an update event.
        generateFromModel("template-application-events-java/template/template.js", "members.glue");
        String activate = codeOf("gen/events/members/MemberApprovalActivate.java");
        assertTrue(activate.contains("class MemberApprovalActivate implements JavaDelegate"),
                "the setter should be generated as a Flowable JavaDelegate");
        assertTrue(activate.contains("import gen.members.data.member.MemberEntity") && activate.contains("execution.getVariable(\"Id\")"),
                "the setter should import the entity from its real Java package and read the PK process variable");
        assertTrue(
                activate.contains(
                        "repository.updateAuthored(((Number) key).intValue(), java.util.Collections.singletonMap(\"Status\", \"ACTIVE\"))"),
                "the setter should persist the field via the targeted authored write (the field and the audit columns)");
        assertFalse(activate.contains("updateWithoutEvent"),
                "the setter must NOT full-row merge (updateWithoutEvent) - that reverts concurrent writes to other columns");
        assertTrue(codeOf("gen/events/members/MemberApprovalReject.java").contains("\"Status\", \"REJECTED\""),
                "the reject setter should persist the rejected status via the targeted write");
        // The transition IS observable: the setter publishes the dedicated -transitioned topic (the
        // status-reached channel for posting glue / integrations), which reactions never listen on -
        // so onUpdate reactions still do not re-fire, but a consumer can bind the transition. The
        // topic prefix is the PROJECT name (matching the DAO's create/-updated topics), not the
        // intent model name - here the IT's workspace project.
        // The publish is deferred to the END of the synchronous BPMN chain (after-commit): a service
        // task following the setter (a number-generation delegate) runs in the same Flowable command,
        // and the async consumer re-loads the source on receive - it must observe those writes.
        assertTrue(
                activate.contains("Process.executeAfterCommit(")
                        && activate.contains("Producer.sendToTopicDurable(\"" + PROJECT + "-Member-Member-transitioned\", transitioned)"),
                "the setter should publish the -transitioned topic after the BPMN chain commits");
    }

    @Test
    void delegate_service_task_binds_a_client_java_delegate_via_flowable_class_with_injected_fields() {
        // A serviceTask with a `delegate` names an author-provided client JavaDelegate FQN. Unlike
        // setField/setRelationField (bound to a generated gen.events delegate through ${JavaTask}) or a
        // bare serviceTask (bound to a scaffolded custom.<Step> stub), a delegate is bound via
        // flowable:class so Flowable injects the declared `fields` into it. The delegate lives in the
        // document's OWN project (it manages the entity through its generated repository).
        String yaml = """
                name: invoicing
                entities:
                  - name: Invoice
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, length: 100 }
                processes:
                  - name: IssueInvoice
                    trigger: { onCreate: Invoice }
                    steps:
                      - { name: review, kind: userTask, args: { assignee: clerk, form: ReviewInvoice } }
                      - name: generateNumber
                        kind: serviceTask
                        args:
                          delegate: custom.invoicing.DocumentNumberGeneratorDelegate
                          fields: { type: "Sales Invoice" }
                          next: done
                      - { name: done, kind: end }
                forms:
                  - { name: ReviewInvoice, forEntity: Invoice, fields: [number], actions: [submit] }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        // BPMN: the delegate step binds flowable:class (NOT ${JavaTask}) and injects each field.
        String bpmn = contentOf("IssueInvoice.bpmn");
        assertTrue(
                bpmn.contains("<serviceTask id=\"generateNumber\" name=\"Generate Number\"")
                        && bpmn.contains("flowable:class=\"custom.invoicing.DocumentNumberGeneratorDelegate\""),
                "a delegate service task should bind flowable:class to the author-named client delegate");
        assertFalse(bpmn.contains("id=\"generateNumber\"") && bpmn.contains("flowable:delegateExpression=\"${JavaTask}\""),
                "a delegate service task must not fall back to the ${JavaTask} dispatcher");
        assertTrue(bpmn.contains("<flowable:field name=\"type\">") && bpmn.contains("<![CDATA[Sales Invoice]]>"),
                "each delegate field should be emitted as an injectable flowable:field");
        assertFalse(bpmn.contains("custom.GenerateNumber"), "a delegate service task must not scaffold a custom/ stub");
    }

    @Test
    void call_step_binds_a_java_class_like_a_delegate_and_reports_a_typescript_handler_as_deprecated() {
        // #8009: a `call:` naming a Java class is bound exactly as `delegate:` binds it (flowable:class,
        // built and injected by the client bean container), so a Java application needs no JavaScript
        // engine for it. A `call:` naming a TypeScript handler keeps its ${JSTask} task - an existing
        // process keeps working - and the generate response tells the author it is deprecated.
        String yaml = """
                name: archiving
                entities:
                  - name: Document
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: title, type: string, length: 100 }
                processes:
                  - name: ArchiveDocument
                    trigger: { onCreate: Document }
                    steps:
                      - { name: archive,     kind: serviceTask, args: { call: custom/DocumentArchiver.java } }
                      - { name: notifyOwner, kind: serviceTask, args: { call: custom/notify-owner.ts } }
                      - { name: done, kind: end }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("warnings", hasItem(containsString(
                                                         "step [notifyOwner] call [custom/notify-owner.ts] names a TypeScript/JavaScript handler, which is deprecated")))
                                                 .body("warnings", hasItem(containsString("bind it with `delegate:`")))
                                                 .body("warnings", not(hasItem(containsString("[archive]")))));

        String bpmn = contentOf("ArchiveDocument.bpmn");
        assertTrue(
                bpmn.contains("<serviceTask id=\"archive\" name=\"Archive\"")
                        && bpmn.contains("flowable:class=\"custom.DocumentArchiver\""),
                "a Java call must bind its class through flowable:class, as a delegate does");
        assertEquals(1, bpmn.split("\\$\\{JSTask}", -1).length - 1, "only the TypeScript call may emit a JavaScript task");
        assertTrue(
                bpmn.contains("<serviceTask id=\"notifyOwner\" name=\"Notify Owner\"")
                        && bpmn.contains("<![CDATA[" + PROJECT + "/custom/notify-owner.ts]]>"),
                "the TypeScript call keeps its ${JSTask} task and its project-qualified handler path");
        assertFalse(resource("custom/Archive.java").exists(), "a Java call names its own class - no custom/ stub is scaffolded");
    }

    @Test
    void wait_step_and_boundary_timers_emit_catch_event_timers_and_correlating_glue() {
        // BPM events wave 1 (#6327/#6328): a `wait` step parks the process on a message intermediate
        // catch event resumed by a generated correlating listener (by the stamped ProcessId through the
        // `via:` back-reference), and a user task carries a non-cancelling `timeout:` (reminder/SLA)
        // and a cancelling `expire:` (date-field-driven) boundary timer whose date is re-read at task
        // entry by an auto-inserted loader delegate.
        String yaml = """
                name: services
                entities:
                  - name: Case
                    fields:
                      - { name: id,         type: integer, primaryKey: true, generated: true }
                      - { name: subject,    type: string, length: 200 }
                      - { name: validUntil, type: date }
                    relations:
                      - { name: messages, kind: oneToMany, to: CaseMessage }
                  - name: CaseMessage
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: text,     type: string, length: 200 }
                      - { name: internal, type: integer }
                    relations:
                      - { name: case, kind: manyToOne, to: Case, composition: true }
                processes:
                  - name: CaseHandling
                    trigger: { onCreate: Case }
                    steps:
                      - name: work
                        kind: userTask
                        args:
                          assignee: agent
                          timeout: { after: P3D, then: remind }
                          expire: { until: validUntil, then: markExpired }
                          next: done
                      - { name: remind,      kind: serviceTask, args: { setField: subject, value: REMINDED, next: end } }
                      - { name: markExpired, kind: serviceTask, args: { setField: subject, value: EXPIRED, next: end } }
                      - { name: awaitReply,  kind: wait, args: { onCreate: CaseMessage, via: case, when: "internal == 0", next: done } }
                      - { name: done, kind: end }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        // BPMN: the wait emits a definitions-level <message> + an intermediateCatchEvent referencing
        // it; the process id + step name compound keeps the message unique and readable.
        String bpmn = contentOf("CaseHandling.bpmn");
        assertTrue(bpmn.contains("<message id=\"CaseHandlingAwaitReply\" name=\"CaseHandlingAwaitReply\"></message>"),
                "a wait step should declare its message at the definitions level");
        assertTrue(
                bpmn.contains("<intermediateCatchEvent id=\"awaitReply\" name=\"Await Reply\">")
                        && bpmn.contains("<messageEventDefinition messageRef=\"CaseHandlingAwaitReply\"></messageEventDefinition>"),
                "a wait step should park on a message intermediate catch event");

        // Boundary timers: timeout = non-cancelling timeDuration, expire = cancelling timeDate bound
        // to the variable the loader publishes; each routes its own flow to the `then` branch.
        assertTrue(
                bpmn.contains("<boundaryEvent id=\"workTimeout\" attachedToRef=\"work\" cancelActivity=\"false\">")
                        && bpmn.contains("<timeDuration>P3D</timeDuration>"),
                "timeout should emit a non-cancelling boundary timer with the literal ISO duration");
        assertTrue(
                bpmn.contains("<boundaryEvent id=\"workExpire\" attachedToRef=\"work\" cancelActivity=\"true\">")
                        && bpmn.contains("<timeDate>${__workExpireDate}</timeDate>"),
                "expire should emit a cancelling boundary timer armed from the loader's process variable");
        assertTrue(
                bpmn.contains("sourceRef=\"workTimeout\" targetRef=\"remind\"")
                        && bpmn.contains("sourceRef=\"workExpire\" targetRef=\"markExpired\""),
                "each boundary timer should flow to its `then` branch");
        assertTrue(bpmn.contains("BPMNShape_workTimeout") && bpmn.contains("BPMNShape_workExpire"),
                "the boundary events need DI shapes or the modeler opens them detached");

        // The expire date loader is inserted BEFORE the user task (re-read at task entry).
        assertTrue(
                bpmn.contains("<serviceTask id=\"loadCaseHandlingWorkExpire\"")
                        && bpmn.contains("gen.events.services.LoadCaseHandlingWorkExpire"),
                "an expire timer should insert the generated date-loader delegate");
        assertTrue(onlyIndexOf(bpmn, "id=\"loadCaseHandlingWorkExpire\"") < onlyIndexOf(bpmn, "<userTask id=\"work\""),
                "the expire date loader must run before the user task it arms");

        // Glue: the waits + timerLoaders collections drive the events template.
        String glue = contentOf("services.glue");
        assertTrue(glue.contains("\"waits\"") && glue.contains("\"messageName\": \"CaseHandlingAwaitReply\""),
                "the glue should carry the waits collection with the catch event's message name");
        assertTrue(glue.contains("\"timerLoaders\"") && glue.contains("\"variable\": \"__workExpireDate\""),
                "the glue should carry the timerLoaders collection with the timer variable");

        // Generated handlers: the wait listener binds the CHILD entity's create topic, resolves the
        // parent through the via FK, and correlates fail-soft on its stamped ProcessId; the loader
        // publishes the java.util.Date due value with the end-of-day semantics for a `date` field.
        generateFromModel("template-application-events-java/template/template.js", "services.glue");
        String wait = codeOf("gen/events/services/CaseHandlingAwaitReplyWait.java");
        assertTrue(wait.contains("class CaseHandlingAwaitReplyWait implements MessageHandler"),
                "the wait listener should be a self-describing MessageHandler");
        assertTrue(wait.contains("return \"" + PROJECT + "-Case-CaseMessage\";"),
                "the wait listener should bind the event entity's create topic (raw perspective)");
        assertTrue(wait.contains("java.util.Objects.equals(entity.Internal, 0)"),
                "the when guard should gate the correlation on the event record");
        assertTrue(wait.contains("new CaseRepository().findById(entity.Case)"),
                "the listener should resolve the ProcessId-carrying record through the via FK");
        assertTrue(
                wait.contains("ProcessStamps.idFor(carrier.ProcessIds, \"CaseHandling\")")
                        && wait.contains("Process.deliverMessageEvent(instance, \"CaseHandlingAwaitReply\")"),
                "the listener should deliver the catch event's message to THIS process's stamped instance (#6862), keeping it"
                        + " when the instance has not reached the wait yet (#8106)");
        assertTrue(
                bpmn.contains("${EarlyMessages.checkWhenArmed(execution)}") && bpmn.contains("${EarlyMessages.consumed(execution)}")
                        && bpmn.contains("${EarlyMessages.discardAll(execution)}"),
                "the wait consumes an event kept for it once armed, and the user task discards what arrived before it completed (#8106)");
        // Fail-soft, but not blind (#7230): only the platform's IllegalArgumentException - not parked,
        // or already ended - is the expected no-op; every other failure leaves an instance that IS
        // parked here parked forever, and is logged with its throwable.
        assertTrue(wait.contains("catch (IllegalArgumentException ended)") && wait.contains("LOG.debug("),
                "the ended-instance miss should be caught by its own type, not by a blanket RuntimeException");
        assertTrue(wait.contains("catch (RuntimeException failed)") && wait.contains("LOG.warn(\"Could not resume")
                && wait.contains("failed);"), "any other correlation failure should be logged with the throwable");
        assertFalse(wait.contains("catch (RuntimeException notParked)"),
                "the empty catch that treated every failure as not-parked should be gone");
        String loader = codeOf("gen/events/services/LoadCaseHandlingWorkExpire.java");
        assertTrue(loader.contains("class LoadCaseHandlingWorkExpire implements JavaDelegate"),
                "the expire date loader should be a Flowable JavaDelegate");
        assertTrue(loader.contains("execution.setVariable(\"__workExpireDate\", due)"),
                "the loader should publish the variable the boundary timer's timeDate binds to");
        assertTrue(loader.contains("plusDays(1).atStartOfDay"),
                "a `date` expire field names the LAST valid day - the timer arms at the start of the day after it");
        assertTrue(loader.contains("9999-12-31"), "a null date must arm a far-future due so the timer never fires");
    }

    @Test
    void the_status_channel_is_bindable_by_notifications_and_waits() {
        // -transitioned and -updated are disjoint channels: a workflow setRelationField, a transitions:
        // button and a generates completion hook publish the former and never the latter, so the whole
        // -updated half of the DSL was deaf to every status the system itself wrote. A notification on
        // onUpdate simply never fired, and a wait on onUpdate parked forever - while abortOn: bound
        // that same channel, so a transition could KILL an instance but never resume one.
        writeIntent("""
                name: fines
                entities:
                  - name: FineStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Driver
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: email, type: string }
                  - name: Fine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                    relations:
                      - { name: driver, kind: manyToOne, to: Driver }
                      - { name: Status, kind: manyToOne, to: FineStatus, function: EntityStatus, init: 1 }
                seeds:
                  - name: fineStatuses
                    entity: FineStatus
                    rows:
                      - { id: 1, name: NEW }
                      - { id: 2, name: IDENTIFIED }
                processes:
                  - name: Identify
                    trigger: { onCreate: Fine }
                    steps:
                      - { name: attribute, kind: serviceTask, args: { setRelationField: Status, value: IDENTIFIED } }
                      - { name: awaitAttribution, kind: wait, args: { onTransition: Fine, next: done } }
                      - { name: done, kind: end }
                notifications:
                  - name: fineAttributed
                    event: { onTransition: Fine }
                    to: driver.email
                    subject: "Fine {number} attributed"
                    body: "Your fine has been attributed to you."
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "fines.glue");

        // The notification subscribes to the channel the setter actually publishes on...
        String notification = contentOf("gen/events/fines/FineAttributedNotification.java");
        assertTrue(notification.contains("return \"" + PROJECT + "-Fine-Fine-transitioned\";"),
                "an onTransition notification must bind the -transitioned topic, got: " + notification);
        // ...and so does the wait, which is what lets a transition RESUME a parked instance.
        String wait = contentOf("gen/events/fines/IdentifyAwaitAttributionWait.java");
        assertTrue(wait.contains("return \"" + PROJECT + "-Fine-Fine-transitioned\";"),
                "an onTransition wait must bind the -transitioned topic, got: " + wait);
        // The setter on the same entity is the publisher the two now hear.
        String setter = contentOf("gen/events/fines/IdentifyAttribute.java");
        assertTrue(setter.contains("Producer.sendToTopicDurable(\"" + PROJECT + "-Fine-Fine-transitioned\", transitioned)"),
                "the setter must publish the very topic the notification and the wait subscribe to");
    }

    @Test
    void step_resilience_emits_retry_cycle_error_boundary_clear_listener_and_error_glue() {
        // Declarative step resilience (#6762): a delegate serviceTask's `retry: { count, every }`
        // becomes a Flowable failed-job retry cycle (R<count+1> - the R number counts TOTAL attempts),
        // `onError:` an error boundary event catching the INTENT_STEP_FAILED error the
        // engine-bpm-flowable conversion raises for the final failed attempt, a `setField` value of
        // {error} a read of the published failure-message variable, and a var's `clearAfter` an
        // end-listener removing the value (a generated credential must not survive in the history).
        String yaml =
                """
                        name: provisioning
                        entities:
                          - name: ProvisioningStatus
                            function: Setting
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: name, type: string }
                          - name: TenantApplication
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: failureMessage, type: string }
                            relations:
                              - { name: Status, kind: manyToOne, to: ProvisioningStatus, function: EntityStatus, init: 1 }
                        processes:
                          - name: TenantProvisioning
                            trigger: { onCreate: TenantApplication }
                            vars:
                              - { name: dbPassword, clearAfter: provisionApp }
                            steps:
                              - { name: createSchema, kind: serviceTask, args: { delegate: custom.SchemaProvisioner, produces: [dbPassword], retry: { count: 3, every: PT30S }, onError: recordFailure } }
                              - { name: provisionApp, kind: serviceTask, args: { delegate: custom.AppProvisioner, uses: [dbPassword], retry: { count: 5, every: PT1M }, onError: recordFailure, next: notifyOwner } }
                              - { name: notifyOwner, kind: serviceTask, args: { notify: { to: owner@example.com, subject: "Tenant provisioned", body: "Ready." }, retry: { count: 1, every: PT5S }, onError: recordFailure, next: done } }
                              - { name: recordFailure, kind: serviceTask, args: { setField: failureMessage, value: "{error}", next: markFailed } }
                              - { name: markFailed, kind: serviceTask, args: { setRelationField: Status, value: 3, next: end } }
                              - { name: done, kind: end }
                        """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        // BPMN: the retry cycle rides the delegate task's extensionElements; count is FURTHER
        // attempts, so count: 3 = R4 (four total) and count: 5 = R6.
        String bpmn = contentOf("TenantProvisioning.bpmn");
        assertTrue(bpmn.contains("<flowable:failedJobRetryTimeCycle>R4/PT30S</flowable:failedJobRetryTimeCycle>"),
                "retry count: 3 should emit an R4 failed-job retry cycle");
        assertTrue(bpmn.contains("<flowable:failedJobRetryTimeCycle>R6/PT1M</flowable:failedJobRetryTimeCycle>"),
                "retry count: 5 should emit an R6 failed-job retry cycle");

        // onError: one <error> definition plus a cancelling boundary event per declaring step, each
        // flowing to the declared error route like a decision branch.
        assertTrue(bpmn.contains("<error id=\"intentStepError\" name=\"Intent Step Error\" errorCode=\"INTENT_STEP_FAILED\"></error>"),
                "onError should declare the intent error once at the definitions level");
        assertTrue(
                bpmn.contains("<boundaryEvent id=\"createSchemaError\" attachedToRef=\"createSchema\" cancelActivity=\"true\">")
                        && bpmn.contains("<errorEventDefinition errorRef=\"intentStepError\"></errorEventDefinition>"),
                "each onError step should carry a cancelling error boundary event");
        assertTrue(
                bpmn.contains("sourceRef=\"createSchemaError\" targetRef=\"recordFailure\"")
                        && bpmn.contains("sourceRef=\"provisionAppError\" targetRef=\"recordFailure\""),
                "each error boundary should flow to the onError step");
        assertFalse(bpmn.contains("sourceRef=\"provisionApp\" targetRef=\"recordFailure\""),
                "the main flow must route around the error steps");
        assertTrue(bpmn.contains("BPMNShape_createSchemaError") && bpmn.contains("BPMNEdge_flow_createSchemaError_then"),
                "the error boundary needs its DI shape and edge or the modeler opens it detached");

        // #7056: a `notify:` step is the second shape step resilience applies to. Its element is the
        // ${JavaTask} delegate-expression one, so the cycle has to share the extensionElements block
        // with the handler field the dispatcher reads - and the boundary machinery is shape-agnostic.
        int send = bpmn.indexOf("<serviceTask id=\"notifyOwner\"");
        int sendHandler = bpmn.indexOf("TenantProvisioningNotifyOwnerSend");
        int sendCycle = bpmn.indexOf("R2/PT5S");
        int afterSend = bpmn.indexOf("<serviceTask id=\"recordFailure\"");
        assertTrue(send >= 0 && send < sendHandler && sendHandler < sendCycle && sendCycle < afterSend,
                "the send's retry cycle should ride its own element, after its handler field");
        assertTrue(bpmn.contains("<flowable:failedJobRetryTimeCycle>R2/PT5S</flowable:failedJobRetryTimeCycle>"),
                "the send's retry count: 1 should emit an R2 failed-job retry cycle");
        assertTrue(bpmn.contains("<serviceTask id=\"notifyOwner\" name=\"Notify Owner\" flowable:async=\"true\""),
                "the send must keep its async boundary - a retry cycle only re-runs an async job");
        assertTrue(
                bpmn.contains("<boundaryEvent id=\"notifyOwnerError\" attachedToRef=\"notifyOwner\" cancelActivity=\"true\">")
                        && bpmn.contains("sourceRef=\"notifyOwnerError\" targetRef=\"recordFailure\""),
                "the send should carry its own cancelling error boundary, routed like a delegate's");

        // clearAfter: an end-listener on the completing step removes the credential from the
        // instance data (and thereby from the history).
        assertTrue(bpmn.contains(
                "<flowable:executionListener event=\"end\" expression=\"${execution.removeVariable('dbPassword')}\"></flowable:executionListener>"),
                "clearAfter should emit an end-listener clearing the declared var");

        // Glue: the {error} setter is flagged so the template reads the failure-message variable.
        String glue = contentOf("provisioning.glue");
        assertTrue(glue.contains("\"errorMessage\": \"true\""), "the {error} setter should carry the errorMessage flag");

        // Generated handler: the recordFailure setter reads the variable the runtime conversion
        // published just before it raised the caught BPMN error; the literal setter path is untouched.
        generateFromModel("template-application-events-java/template/template.js", "provisioning.glue");
        String setter = codeOf("gen/events/provisioning/TenantProvisioningRecordFailure.java");
        assertTrue(setter.contains("execution.getVariable(\"__errorMessage\")"),
                "the {error} setter should read the published failure message");
        assertFalse(setter.contains("\"{error}\""), "the {error} token must never be written as a literal");
        String relationSetter = codeOf("gen/events/provisioning/TenantProvisioningMarkFailed.java");
        assertTrue(relationSetter.contains("updateAuthored") && relationSetter.contains("singletonMap(\"Status\", 3)"),
                "the relation setter keeps assigning the unquoted seed id");
    }

    @Test
    void parse_rejects_an_arrival_mapping_that_cannot_hold() {
        // The whole point of the uniqueness rule: a lookup on a non-unique field could match several
        // rows, and silently picking one is worse than failing. Reported together with the rest, so an
        // author fixes the arrival in one pass rather than one message at a time.
        String yaml = """
                name: provisioning
                entities:
                  - name: Tenant
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: tenantId, type: string, unique: true }
                      - { name: name, type: string }
                  - name: TenantUserAssignment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: email, type: string }
                    relations:
                      - { name: tenant, kind: manyToOne, to: Tenant }
                inbound:
                  - name: userAssignments
                    source: { queue: assignments }
                    accept: { type: [a, b] }
                    create: TenantUserAssignment
                    map:
                      emial: email
                      tenant: { lookup: Tenant, by: name, form: tenantName }
                """;
        restAssuredExecutor.execute(() -> given().contentType("text/plain")
                                                 .body(yaml)
                                                 .when()
                                                 .post(PARSE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasItems(
                                                         "inbound [userAssignments] accept [type] must be a scalar - a gate compares an envelope key with one value",
                                                         "inbound [userAssignments] map [emial] is not a field or a to-one relation of [TenantUserAssignment]",
                                                         "inbound [userAssignments] map [tenant] lookup declares unknown key [form] - a lookup names lookup, by and from",
                                                         "inbound [userAssignments] map [tenant] lookup has no from - the envelope key carrying the business key",
                                                         "inbound [userAssignments] map [tenant] lookup matches on [name], which is not unique on [Tenant] - declare unique: true on it,"
                                                                 + " since a lookup that could match several rows would silently pick one")));
    }

    @Test
    void parse_rejects_malformed_step_resilience_and_undeclared_vars() {
        // The resilience vocabulary is validated like every other step arg: a typo inside retry, a
        // dangling onError, an undeclared produces/uses name, a clearAfter to nowhere and an {error}
        // no route ever reaches are all parse errors - reported together, with exact positions.
        String yaml =
                """
                        name: provisioning
                        entities:
                          - name: TenantApplication
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: failureMessage, type: string }
                          - name: TenantContact
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: email, type: string }
                            relations:
                              - { name: tenant, kind: manyToOne, to: TenantApplication }
                        processes:
                          - name: TenantProvisioning
                            trigger: { onCreate: TenantApplication }
                            vars:
                              - { name: dbPassword, clearAfter: nowhere }
                            steps:
                              - { name: createSchema, kind: serviceTask, args: { delegate: custom.SchemaProvisioner, produces: [dbPasword], retry: { cout: 3, every: 30seconds }, onError: recordFailur } }
                              - { name: recordFailure, kind: serviceTask, args: { setField: failureMessage, value: "{error}", next: end, retry: { count: 1, every: PT5S } } }
                              - { name: hold, kind: serviceTask, args: { notify: { forEach: TenantContact, to: email, subject: "Held", body: "." }, onError: end, next: end } }
                        """;
        restAssuredExecutor.execute(() -> given().contentType("text/plain")
                                                 .body(yaml)
                                                 .when()
                                                 .post(PARSE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasItems(
                                                         "process [TenantProvisioning] step [createSchema] retry declares unknown key [cout] - did you mean [count]?",
                                                         "process [TenantProvisioning] step [createSchema] retry `every` [30seconds] is not an ISO-8601 duration (e.g. PT30S, PT1M)",
                                                         "process [TenantProvisioning] step [createSchema] `onError` references unknown step [recordFailur]",
                                                         "process [TenantProvisioning] step [createSchema] produces names undeclared var [dbPasword] - declare it under the process `vars:`",
                                                         "process [TenantProvisioning] var [dbPassword] clearAfter references unknown step [nowhere]",
                                                         "process [TenantProvisioning] step [recordFailure] setField value {error} is only resolvable on a step reachable from an onError route",
                                                         // #7056: the keys apply to a delegate: or a notify: step. A setter is refused
                                                         // because a
                                                         // check-gated status write is refused synchronously to the person who acted, and a
                                                         // fan-out send because it never fails the task, so neither key could ever fire
                                                         // there.
                                                         "process [TenantProvisioning] step [recordFailure] declares retry but is neither a `delegate:` nor a `notify:` service task"
                                                                 + " - step resilience applies to those two shapes (a check-gated status write is refused synchronously to the"
                                                                 + " person who acted, so its failure must not be routed away)",
                                                         "process [TenantProvisioning] step [hold] declares onError on a fan-out notify (forEach) - a fan-out sends per row and is"
                                                                 + " fail-soft per row, so the step never fails and nothing would retry or route; observe the delivery with"
                                                                 + " `outcome:` and an `event: { onNotifyFailed: <Entity> }` consumer")));
    }

    @Test
    void abort_on_emits_an_interrupting_event_subprocess_and_correlating_glue() {
        // BPM events wave 2 (#6340): abortOn cancels the in-flight instance when the trigger entity
        // transitions into a listed status - an interrupting message event subprocess (terminate end)
        // fired by a MessageHandler on the -transitioned topic. The `then` cleanup is abort-only:
        // pulled out of the main chain and re-emitted inside the event subprocess.
        String yaml = """
                name: orders2
                entities:
                  - name: OrderStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesOrder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
                processes:
                  - name: OrderApproval
                    trigger: { onCreate: SalesOrder }
                    abortOn: { status: [4, 5], then: markVoid }
                    steps:
                      - { name: confirm, kind: userTask, args: { assignee: manager, form: ConfirmOrder, next: done } }
                      - { name: markVoid, kind: serviceTask, args: { setRelationField: Status, value: 8 } }
                      - { name: done, kind: end }
                forms:
                  - { name: ConfirmOrder, forEntity: SalesOrder, fields: [Status], actions: [confirm] }
                seeds:
                  - name: order-statuses
                    entity: OrderStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 4, name: CANCELLED }
                      - { id: 5, name: REJECTED }
                      - { id: 8, name: VOID }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        String bpmn = contentOf("OrderApproval.bpmn");
        assertTrue(bpmn.contains("<message id=\"OrderApprovalAbort\" name=\"OrderApprovalAbort\">"),
                "abortOn should declare the abort message at the definitions level");
        assertTrue(bpmn.contains("<subProcess id=\"OrderApprovalAbortHandler\"") && bpmn.contains("triggeredByEvent=\"true\""),
                "abortOn should emit a triggeredByEvent subprocess");
        assertTrue(
                bpmn.contains("<startEvent id=\"OrderApprovalAbortStart\" isInterrupting=\"true\">")
                        && bpmn.contains("<messageEventDefinition messageRef=\"OrderApprovalAbort\">"),
                "the abort handler should start on the interrupting abort message");
        assertTrue(bpmn.contains("<terminateEventDefinition>"), "the abort handler should terminate the whole instance");
        // The abort-only cleanup is inside the handler, NOT in the main flow: its only incoming flow
        // is from the abort start event, and the main flow routes confirm straight to the end (`next:
        // done`) - never through markVoid.
        assertTrue(bpmn.contains("<serviceTask id=\"markVoid\"") && bpmn.contains("gen.events.orders2.OrderApprovalMarkVoid"),
                "the abort-only cleanup serviceTask should be emitted (inside the handler) bound to its setter delegate");
        assertTrue(bpmn.contains("sourceRef=\"OrderApprovalAbortStart\" targetRef=\"markVoid\""),
                "the abort handler's start event should flow into the cleanup");
        assertFalse(
                bpmn.contains("sourceRef=\"confirm\" targetRef=\"markVoid\"")
                        || bpmn.contains("sourceRef=\"start\" targetRef=\"markVoid\""),
                "the abort-only cleanup must not be reached from the main flow");
        assertTrue(bpmn.contains("BPMNShape_OrderApprovalAbortHandler"), "the event subprocess needs a DI shape");

        String glue = contentOf("orders2.glue");
        assertTrue(glue.contains("\"aborts\"") && glue.contains("\"messageName\": \"OrderApprovalAbort\""),
                "the glue should carry the aborts collection with the abort message name");

        generateFromModel("template-application-events-java/template/template.js", "orders2.glue");
        String abort = codeOf("gen/events/orders2/OrderApprovalAbort.java");
        assertTrue(abort.contains("class OrderApprovalAbort implements MessageHandler"),
                "the abort listener should be a self-describing MessageHandler");
        assertTrue(abort.contains("return \"" + PROJECT + "-SalesOrder-SalesOrder-transitioned\";"),
                "the abort listener should bind the trigger entity's -transitioned topic");
        assertTrue(abort.contains("entity.Status == 4") && abort.contains("entity.Status == 5"),
                "the abort listener should match the declared abort statuses");
        assertTrue(
                abort.contains("ProcessStamps.idFor(entity.ProcessIds, \"OrderApproval\")")
                        && abort.contains("Process.correlateMessageEvent(instance, \"OrderApprovalAbort\""),
                "the abort listener should abort ITS OWN instance, not whichever flow stamped the record last (#6862)");
        // Fail-soft, but not blind (#7230): the not-in-scope miss is typed and quiet, anything else is
        // a flow still running over a record whose status says it is over - logged with its throwable.
        assertTrue(abort.contains("catch (IllegalArgumentException notAborting)") && abort.contains("LOG.debug("),
                "the not-in-abort-scope miss should be caught by its own type, not by a blanket RuntimeException");
        assertTrue(abort.contains("catch (RuntimeException failed)") && abort.contains("LOG.warn(\"Could not abort")
                && abort.contains("failed);"), "any other correlation failure should be logged with the throwable");
        assertFalse(abort.contains("catch (RuntimeException notAborting)"),
                "the empty catch that treated every failure as not-aborting should be gone");
    }

    @Test
    void parallel_step_emits_a_fork_join_parallel_gateway_pair() {
        // #6556: a `kind: parallel` step runs its branch steps concurrently and joins before `next`.
        // Two reviews run at once; both must complete before consolidate. Emitted as a diverging
        // parallelGateway (the fork) + a synthesized converging one (<fork>Join); the branch steps and
        // the join are off the linear chain (the fork never falls through to consolidate directly).
        String yaml = """
                name: orders3
                entities:
                  - name: OrderStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesOrder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
                processes:
                  - name: OrderReview
                    trigger: { onCreate: SalesOrder }
                    steps:
                      - { name: reviews, kind: parallel, args: { branches: [techReview, commercialReview], next: consolidate } }
                      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder } }
                      - { name: commercialReview, kind: userTask, args: { assignee: manager, form: ReviewOrder } }
                      - { name: consolidate, kind: serviceTask, args: { setRelationField: Status, value: 2 } }
                      - { name: done, kind: end }
                forms:
                  - { name: ReviewOrder, forEntity: SalesOrder, fields: [Status], actions: [approve] }
                seeds:
                  - name: order-statuses
                    entity: OrderStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: REVIEWED }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        String bpmn = contentOf("OrderReview.bpmn");
        assertTrue(bpmn.contains("<parallelGateway id=\"reviews\""), "the fork is a diverging parallelGateway");
        assertTrue(bpmn.contains("<parallelGateway id=\"reviewsJoin\""), "a converging join parallelGateway is synthesized");
        // The fork fans an unconditioned flow to each branch, each branch flows to the join, and the
        // join flows once to `next`.
        assertTrue(bpmn.contains("sourceRef=\"reviews\" targetRef=\"techReview\"")
                && bpmn.contains("sourceRef=\"reviews\" targetRef=\"commercialReview\""), "the fork flows to both branches");
        assertTrue(bpmn.contains("sourceRef=\"techReview\" targetRef=\"reviewsJoin\"")
                && bpmn.contains("sourceRef=\"commercialReview\" targetRef=\"reviewsJoin\""), "both branches flow into the join");
        assertTrue(bpmn.contains("sourceRef=\"reviewsJoin\" targetRef=\"consolidate\""), "the join flows on to `next`");
        // The fork must NOT fall through the linear chain into the branches' successor.
        assertFalse(bpmn.contains("sourceRef=\"reviews\" targetRef=\"consolidate\""),
                "the fork must fan to branches, not fall through linearly to consolidate");
        assertTrue(bpmn.contains("<userTask id=\"techReview\"") && bpmn.contains("<userTask id=\"commercialReview\""),
                "the branch user tasks are emitted");
        assertTrue(bpmn.contains("BPMNShape_reviewsJoin") && bpmn.contains("BPMNShape_reviews"),
                "the fork and join gateways get DI shapes");
    }

    @Test
    void parallel_branches_chain_onward_and_nest() {
        // #6568: a branch is a CHAIN - the first branch runs two steps before joining, and the second is
        // itself a `parallel` whose own join (declaring no `next`) flows into the enclosing one.
        String yaml = """
                name: orders4
                entities:
                  - name: OrderStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesOrder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
                processes:
                  - name: OrderReview
                    trigger: { onCreate: SalesOrder }
                    steps:
                      - { name: reviews, kind: parallel, args: { branches: [techReview, commercial], next: consolidate } }
                      - { name: techReview, kind: userTask, args: { assignee: manager, form: ReviewOrder, next: techSignoff } }
                      - { name: techSignoff, kind: serviceTask, args: { setRelationField: Status, value: 2 } }
                      - { name: commercial, kind: parallel, args: { branches: [pricing, legal] } }
                      - { name: pricing, kind: userTask, args: { assignee: manager, form: ReviewOrder } }
                      - { name: legal, kind: userTask, args: { assignee: manager, form: ReviewOrder } }
                      - { name: consolidate, kind: serviceTask, args: { setRelationField: Status, value: 3 } }
                      - { name: done, kind: end }
                forms:
                  - { name: ReviewOrder, forEntity: SalesOrder, fields: [Status], actions: [approve] }
                seeds:
                  - name: order-statuses
                    entity: OrderStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: SIGNED }
                      - { id: 3, name: REVIEWED }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        String bpmn = contentOf("OrderReview.bpmn");
        // Branch 1 runs its own chain and joins at the step that declares no routing.
        assertTrue(bpmn.contains("sourceRef=\"reviews\" targetRef=\"techReview\""), "the fork enters the branch at its first step");
        assertTrue(bpmn.contains("sourceRef=\"techReview\" targetRef=\"techSignoff\""), "the branch chains on to its own `next`");
        assertTrue(bpmn.contains("sourceRef=\"techSignoff\" targetRef=\"reviewsJoin\""), "the branch terminal joins");
        assertFalse(bpmn.contains("sourceRef=\"techSignoff\" targetRef=\"commercial\""),
                "a branch step must not fall through into the next declared step");
        // Branch 2 is a nested fork with its own gateway pair, joining into the enclosing join.
        assertTrue(bpmn.contains("<parallelGateway id=\"commercial\"") && bpmn.contains("<parallelGateway id=\"commercialJoin\""),
                "the nested fork gets its own gateway pair");
        assertTrue(bpmn.contains("sourceRef=\"commercial\" targetRef=\"pricing\"")
                && bpmn.contains("sourceRef=\"commercial\" targetRef=\"legal\""), "the nested fork fans to its own branches");
        assertTrue(
                bpmn.contains("sourceRef=\"pricing\" targetRef=\"commercialJoin\"")
                        && bpmn.contains("sourceRef=\"legal\" targetRef=\"commercialJoin\""),
                "the nested branches join into the nested join");
        assertTrue(bpmn.contains("sourceRef=\"commercialJoin\" targetRef=\"reviewsJoin\""),
                "a nested fork with no `next` joins into the enclosing join");
        assertTrue(bpmn.contains("sourceRef=\"reviewsJoin\" targetRef=\"consolidate\""), "the outer join flows on to `next`");
        assertFalse(bpmn.contains("sourceRef=\"end\""), "the end event must have no outgoing sequence flow");
    }

    @Test
    void field_major_false_is_kept_off_the_list_via_widget_is_major() {
        // `major: false` on a field maps to the model's widgetIsMajor="false" so the entity list table
        // omits that column (the field is still shown in forms + the details pane). Default is true.
        String yaml = """
                name: catalog
                entities:
                  - name: Product
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: name,  type: string,  required: true, length: 100 }
                      - { name: notes, type: text,    major: false }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        String model = contentOf("catalog.model");
        assertTrue(model.contains("\"widgetIsMajor\": \"false\""),
                "a field with major: false should emit widgetIsMajor=false so it is excluded from the list table");
        assertTrue(model.contains("\"widgetIsMajor\": \"true\""), "fields default to major (widgetIsMajor=true)");
    }

    @Test
    void scheduled_generation_emits_a_create_from_job_not_a_mail_notification() {
        // A schedule with a `generate` action (scheduled record generation) runs the create-from mapping
        // per matching row on the cron tick: it builds a fresh target through the target's repository (so
        // numbering / status init / calculated fields fire), rather than sending mail. The queried row is
        // the source, so map/defaults render against the job's loop variable "entity".
        String yaml = """
                name: hr
                entities:
                  - name: Employee
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: name,   type: string }
                      - { name: status, type: string }
                  - name: EmployeeTimesheet
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: period, type: date }
                    relations:
                      - { name: Employee, kind: manyToOne, to: Employee }
                schedules:
                  - name: monthly-timesheets
                    cron: "0 0 1 1 * ?"
                    entity: Employee
                    where:
                      - { field: status, op: eq, value: ACTIVE }
                    generate:
                      to: EmployeeTimesheet
                      map:
                        Employee: id
                      defaults:
                        Period: now
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "hr.glue");

        String job = codeOf("gen/events/hr/MonthlyTimesheetsJob.java");
        assertTrue(job.contains("class MonthlyTimesheetsJob implements JobHandler"),
                "a hyphenated schedule name should still yield a valid Java class (pascalIdentifier)");
        assertTrue(job.contains("new EmployeeRepository().findAll("), "the job should query the source rows");
        assertTrue(job.contains(".eq(\"Status\", \"ACTIVE\")"), "the where filter should render as a typed criteria");
        assertTrue(job.contains("for (EmployeeEntity entity : rows)"), "the job should loop the matching rows");
        assertTrue(job.contains(".EmployeeTimesheetEntity target ="), "the job should build a fresh target per row");
        assertTrue(job.contains("target.Employee = entity.Id;"), "map copies the row's field onto the target property");
        assertTrue(job.contains("target.Period = java.time.LocalDate.now();"), "a `now` default renders as today's date");
        assertTrue(job.contains(".EmployeeTimesheetRepository().save(target);"),
                "the target is saved through its generated repository so create-time logic fires");
        assertFalse(job.contains("Mail.send"), "a generate schedule must not emit the notify (mail) path");
        assertFalse(job.contains("existed++"),
                "a schedule that declares no unique: key keeps generating exactly what it did - no guard, no counters");
    }

    @Test
    void a_scheduled_generation_with_a_natural_key_skips_a_row_it_already_generated() {
        // Issue #7070: a tick used to create unconditionally, so a second run of the job - a failed
        // deploy replayed, a Quartz misfire recovery, an admin pressing Run in Monitoring - minted a
        // duplicate target with a duplicate set of children under it. `unique:` names the target
        // properties that identify ONE tick's output; the job looks the target up by those values
        // BEFORE it builds anything and skips the source row, children included.
        String yaml = """
                name: hr
                entities:
                  - name: Employee
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: status, type: string }
                  - name: EmployeeTimesheet
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: period, type: month }
                    relations:
                      - { name: Employee, kind: manyToOne, to: Employee }
                  - name: EmployeeDayAllocation
                    fields:
                      - { name: id,  type: integer, primaryKey: true, generated: true }
                      - { name: day, type: date }
                    relations:
                      - { name: EmployeeTimesheet, kind: manyToOne, to: EmployeeTimesheet }
                schedules:
                  - name: monthly-timesheets
                    cron: "0 0 1 1 * ?"
                    entity: Employee
                    where:
                      - { field: status, op: eq, value: ACTIVE }
                    generate:
                      to: EmployeeTimesheet
                      unique: [Employee, Period]
                      map:
                        Employee: id
                      defaults:
                        Period: now
                      children:
                        - to: EmployeeDayAllocation
                          parent: EmployeeTimesheet
                          forEach: { days: workingDays }
                          dayField: day
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "hr.glue");

        String job = codeOf("gen/events/hr/MonthlyTimesheetsJob.java");
        assertTrue(job.contains(".EmployeeTimesheetRepository().findAll(Criteria.create()"),
                "the guard should query the TARGET before building anything");
        assertTrue(job.contains("Object keyEmployee = entity.Id;"), "the key term reuses the map assignment's own expression");
        assertTrue(job.contains(".eq(\"Employee\", keyEmployee)"), "the guard queries by the value read for that term");
        // The sharp one: a month field's `now` is YearMonth.now().toString(), which is what makes "the
        // same month" comparable at all - a re-derived LocalDate.now() would never match the row the
        // first tick wrote.
        assertTrue(job.contains("Object keyPeriod = java.time.YearMonth.now().toString();"),
                "the key term renders in the target field's own shape, exactly as the assignment does");
        assertTrue(job.contains(".eq(\"Period\", keyPeriod)"), "the period half of the key is queried by that same value");
        // Issue #7134: a key term whose value is null cannot tell two source rows apart, and the
        // lookup used to match NOTHING for it - a duplicate on every re-run, reported as
        // "already existed [0]". The value is now null-safe in the criteria (Criteria.eq binds
        // `is null`) and the weak key is named in the log rather than left to be discovered.
        assertTrue(job.contains("if (keyEmployee == null) {") && job.contains("nullKeyTerms.add(\"Employee\");"),
                "a null key term is detected per row and named");
        assertTrue(job.contains("unique key term(s) {} are null"), "the tick says which key term was null");
        assertTrue(job.indexOf("nullKeyTerms.add(\"Employee\");") < job.indexOf(".eq(\"Employee\", keyEmployee)"),
                "the diagnostic is emitted before the guard runs, so the reason is in the log either way");
        // Skipping the ROW, not just the header: `continue` is what leaves the children alone.
        assertTrue(job.contains("existed++;"), "a row whose target already exists is counted");
        assertTrue(
                job.indexOf(".EmployeeTimesheetRepository().findAll(Criteria.create()") < job.indexOf(".EmployeeTimesheetEntity target ="),
                "the guard must run BEFORE the target is built");
        assertTrue(job.contains("already existed [{}]"), "the tick reports what a re-run did nothing about");
    }

    @Test
    void a_scheduled_generation_is_one_transaction_per_source_row_and_the_row_is_fail_soft() {
        // Issue #7133: the header, its children and their grandchildren were written in a transaction
        // each, so a tick that died halfway left a childless header behind - and once #7070's `unique:`
        // guard found that header, every later run reported "already existed" and the project-month
        // stayed childless forever. One failing row also aborted the whole tick, so every later matching
        // row was silently never generated and the summary line never logged.
        String yaml = """
                name: hr
                entities:
                  - name: Employee
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: status, type: string }
                  - name: EmployeeTimesheet
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: period, type: month }
                    relations:
                      - { name: Employee, kind: manyToOne, to: Employee }
                  - name: EmployeeDayAllocation
                    fields:
                      - { name: id,  type: integer, primaryKey: true, generated: true }
                      - { name: day, type: date }
                    relations:
                      - { name: EmployeeTimesheet, kind: manyToOne, to: EmployeeTimesheet }
                schedules:
                  - name: monthly-timesheets
                    cron: "0 0 1 1 * ?"
                    entity: Employee
                    generate:
                      to: EmployeeTimesheet
                      unique: [Employee, Period]
                      map:
                        Employee: id
                      defaults:
                        Period: now
                      children:
                        - to: EmployeeDayAllocation
                          parent: EmployeeTimesheet
                          forEach: { days: workingDays }
                          dayField: day
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "hr.glue");

        String job = codeOf("gen/events/hr/MonthlyTimesheetsJob.java");
        assertTrue(job.contains("UnitOfWork.run(() -> {"), "the whole generation of one source row is one transaction");
        // The ordering is the point: the header must be built INSIDE the unit, or a refused child still
        // leaves it behind - which is exactly the state the `unique:` guard then reads as "already done".
        assertTrue(job.indexOf("UnitOfWork.run(() -> {") < job.indexOf(".EmployeeTimesheetEntity target ="),
                "the header is created inside the unit, not before it");
        assertTrue(job.indexOf(".EmployeeDayAllocationRepository().save(") > job.indexOf("UnitOfWork.run(() -> {"),
                "the children are written inside the same unit as their header");
        // Per-row fail-soft, like the notify branch: the loop goes on, and the row is counted and named.
        assertTrue(job.contains("} catch (Exception ex) {"), "a refused row must not abort the tick");
        assertTrue(job.contains("failed++;"), "a refused row is counted");
        assertTrue(job.contains("could not generate EmployeeTimesheet from Employee [{}]"), "the refused row is logged with its own key");
        assertTrue(job.contains("failed [{}]"), "the tick's summary reports the rows it could not generate");
    }

    @Test
    void a_scheduled_generation_keeps_its_row_loads_and_unique_guard_inside_the_fail_soft_try() {
        // Issue #7178: #7133 made each row's GENERATION fail-soft, but the row's one-hop relation loads
        // and the `unique:` guard's lookup still ran BEFORE the try. Both read the database, so a throw
        // from either - a connection blip, a foreign key at a row a concurrent delete removed - still
        // aborted the whole tick: every later matching row silently ungenerated, no summary logged.
        String yaml = """
                name: hr
                entities:
                  - name: Department
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Employee
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: status, type: string }
                    relations:
                      - { name: department, kind: manyToOne, to: Department }
                  - name: EmployeeTimesheet
                    fields:
                      - { name: id,             type: integer, primaryKey: true, generated: true }
                      - { name: period,         type: month }
                      - { name: departmentName, type: string }
                    relations:
                      - { name: Employee, kind: manyToOne, to: Employee }
                schedules:
                  - name: monthly-timesheets
                    cron: "0 0 1 1 * ?"
                    entity: Employee
                    generate:
                      to: EmployeeTimesheet
                      unique: [Employee, Period]
                      map:
                        Employee: id
                        departmentName: department.name
                      defaults:
                        Period: now
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "hr.glue");

        String job = codeOf("gen/events/hr/MonthlyTimesheetsJob.java");
        int loop = job.indexOf("for (EmployeeEntity entity : rows) {");
        int tryOpens = job.indexOf("try {", loop);
        int load = job.indexOf("Repository().findById(entity.Department)");
        int guard = job.indexOf(".EmployeeTimesheetRepository().findAll(Criteria.create()");
        int unit = job.indexOf("UnitOfWork.run(() -> {");
        int catches = job.indexOf("} catch (Exception ex) {");
        assertTrue(loop > 0 && tryOpens > 0 && load > 0 && guard > 0 && unit > 0 && catches > 0, "got: " + job);
        // The ordering is the whole fix: the try must open before the first per-row database read.
        assertTrue(tryOpens < load, "the one-hop relation load runs inside the fail-soft try");
        assertTrue(tryOpens < guard, "the `unique:` guard's lookup runs inside the fail-soft try");
        assertTrue(guard < unit && unit < catches, "guard, then generation, then the row's catch - one try encloses all three");
        // Skipping a row whose target exists is still a `continue` - it leaves the try, not the loop.
        int existed = job.indexOf("existed++;");
        assertTrue(tryOpens < existed && existed < catches, "an already-existing row is still skipped from inside the try");
        assertTrue(job.contains("could not generate EmployeeTimesheet from Employee [{}]"),
                "a row that failed on a load or the guard is logged with its own key");
    }

    @Test
    void a_scheduled_notification_keeps_its_row_loads_and_attachment_render_inside_the_fail_soft_try() {
        // Issue #7233: #7023 made each row's SEND fail-soft, but the per-row try enclosed only Mail.send.
        // The row's one-hop relation loads, the render language's load and the attachment render all ran
        // BEFORE it, and every one of them reads the database - so a foreign key at a row a concurrent
        // delete removed, or a print template that fails for ONE document, still aborted the whole
        // dunning run: every later matching row silently never mailed, no summary logged. The generate
        // branch was fixed for exactly this in #7178; this is its twin.
        String yaml = """
                name: billing
                entities:
                  - name: Customer
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: name,   type: string }
                      - { name: email,  type: string }
                      - { name: locale, type: string, length: 5 }
                  - name: Invoice
                    function: Document
                    fields:
                      - { name: id,              type: integer, primaryKey: true, generated: true }
                      - { name: dueDate,         type: date }
                      - { name: reminderOutcome, type: string, length: 128 }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: InvoiceItem
                    function: DocumentItem
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                schedules:
                  - name: overdue-reminders
                    cron: "0 0 8 * * ?"
                    entity: Invoice
                    where:
                      - { field: dueDate, op: lt, value: CURRENT_DATE }
                    notify:
                      to: Customer.email
                      subject: "Invoice {id} is overdue"
                      body: "Dear {Customer.name}, invoice {id} is still unpaid - it is attached."
                      attach: print
                      languageFrom: Customer.locale
                      outcome: reminderOutcome
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "billing.glue");

        String job = codeOf("gen/events/billing/OverdueRemindersJob.java");
        int loop = job.indexOf("for (InvoiceEntity entity : rows) {");
        int recipient = job.indexOf("String to = null;", loop);
        int tryOpens = job.indexOf("try {", loop);
        int load = job.indexOf("new CustomerRepository().findById(entity.Customer)");
        int language = job.indexOf("attachLanguageSource =");
        int message = job.indexOf("Message message = message(entity", loop);
        int send = job.indexOf("Mail.sendAsApplication(");
        int catches = job.indexOf("} catch (Exception ex) {");
        assertTrue(loop > 0 && recipient > 0 && tryOpens > 0 && load > 0 && language > 0 && message > 0 && send > 0 && catches > 0,
                "got: " + job);
        // The ordering is the whole fix: the try must open before the first per-row database read.
        assertTrue(tryOpens < load, "the recipient's one-hop relation load runs inside the fail-soft try");
        assertTrue(load < language && language < message,
                "the render language's load and the message with its attachment follow it, in the same try");
        assertTrue(message < send && send < catches, "message, then send, then the row's catch - one try encloses all of them");
        // The message reads its row again and renders the attachment under the mail's language
        // (#9662, #9663), in the method the row's try calls.
        int messageMethod = job.indexOf("private static Message message(");
        int binding = job.indexOf("User.bindLanguage(language)", messageMethod);
        int render = job.indexOf("Print.render(\"Invoice\",", messageMethod);
        assertTrue(messageMethod > catches && binding > messageMethod && render > binding,
                "the attachment renders under the mail's language: " + job);
        int nextTry = job.indexOf("try {", tryOpens + 1);
        assertTrue(nextTry < 0 || nextTry > catches, "one try encloses the whole row - no second try wraps only the send");
        // The recipient local is declared ahead of the try, so the row's failure line can still name it.
        assertTrue(recipient < tryOpens, "the recipient is declared outside the try the failure line reads it from");
        assertTrue(job.contains("could not mail Invoice [{}] at [{}]\", entity.Id, to, ex"),
                "a row that failed on a load or the render is logged with its own key and recipient");
        // A row with nobody to mail is still a `continue` - it leaves the try, not the loop - and is
        // still counted rather than failed.
        int skipped = job.indexOf("skipped++;");
        assertTrue(tryOpens < skipped && skipped < send, "a row with no recipient is still skipped from inside the try");
        // Both outcome stamps survive: `sent` inside the try, `failed: <reason>` from the catch - so a row
        // that failed on a load or the render is stamped on the record exactly as a bounced mailbox is.
        int stampSent = job.indexOf("stampNotifyOutcome(entity.Id, null);");
        int stampFailed = job.indexOf("stampNotifyOutcome(entity.Id, ex);");
        assertTrue(send < stampSent && stampSent < catches && catches < stampFailed,
                "both delivery outcomes are still stamped, got: " + job);
        assertTrue(job.contains("mailed [{}] of [{}] matching Invoice row(s), no recipient [{}], failed [{}]"),
                "the tick's summary still reports the totals");
    }

    @Test
    void a_dunning_schedule_records_what_it_sent_and_escalates_by_days_past_due() {
        // Issue #7276. A `schedules[].notify` could mail but not RECORD, and could not tell a document
        // three days overdue from one ninety days overdue - so a reminder history filled only from
        // manual clicks, and a seeded Second reminder / Final notice was never applied by the system.
        // One tick now does both: it picks the level off a days-past-due ladder, writes the history row
        // with that level on it, and mails the level's own wording - with the generate's `unique:` key
        // gating the SEND too, so each (invoice, level) goes out exactly once.
        String yaml = """
                name: billing
                entities:
                  - name: ReminderLevel
                    function: Setting
                    fields:
                      - { name: id,           type: integer, primaryKey: true, generated: true }
                      - { name: name,         type: string }
                      - { name: daysAfterDue, type: integer }
                      - { name: wording,      type: string, length: 500 }
                  - name: Customer
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: email, type: string }
                  - name: Invoice
                    function: Document
                    fields:
                      - { name: id,      type: integer, primaryKey: true, generated: true }
                      - { name: dueDate, type: date }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: PaymentReminder
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: sentOn, type: date }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                      - { name: Level,   kind: manyToOne, to: ReminderLevel }
                schedules:
                  - name: overdue-dunning
                    cron: "0 0 8 * * MON"
                    entity: Invoice
                    where:
                      - { field: dueDate, op: lt, value: CURRENT_DATE }
                    escalate:
                      ladder: ReminderLevel
                      after: daysAfterDue
                      since: dueDate
                      into: Level
                    generate:
                      to: PaymentReminder
                      unique: [Invoice, Level]
                      map: { Invoice: id }
                      defaults: { sentOn: now }
                    notify:
                      to: Customer.email
                      subject: "Invoice {id} - {escalation.name}"
                      body: "{escalation.wording}"
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "billing.glue");

        String job = codeOf("gen/events/billing/OverdueDunningJob.java");
        int loop = job.indexOf("for (InvoiceEntity entity : rows) {");
        int ladder = job.indexOf("ReminderLevelEntity escalationCandidate = null;", loop);
        int days = job.indexOf("java.time.temporal.ChronoUnit.DAYS.between(entity.DueDate", loop);
        int notDue = job.indexOf("notDue++;", loop);
        int guard = job.indexOf("PaymentReminderRepository().findAll(Criteria.create()", loop);
        int recipient = job.indexOf("if (to == null || to.isBlank())", loop);
        int create = job.indexOf("UnitOfWork.run(", loop);
        // #7365: the send is the unit of work's last act, so it is the unchecked `mail(...)` call
        // inside the lambda - `Mail.send` itself lives in that helper, below the loop.
        int send = job.indexOf("mail(recipient, message.subject(), message.parts());", loop);
        assertTrue(loop > 0 && ladder > 0 && days > 0 && notDue > 0 && guard > 0 && recipient > 0 && create > 0 && send > 0, "got: " + job);
        // The ladder is read first: which level a row is at decides both what is written and what is
        // said, so it cannot be resolved after either.
        assertTrue(ladder < days && days < notDue && notDue < guard, "the level is picked before the idempotency guard: " + job);
        // The highest threshold the row has PASSED - not the first, and not the bottom rung for a row
        // that has passed none: that row is left for a later tick.
        assertTrue(job.contains("if (level.DaysAfterDue == null || level.DaysAfterDue > overdueDays) {"),
                "a level whose threshold is not reached yet is skipped: " + job);
        assertTrue(job.contains("if (escalationCandidate == null"), "the highest passed threshold wins: " + job);
        // Frozen into the local the write and the message both read: the generation runs inside a
        // lambda, which may only close over an effectively final variable.
        assertTrue(job.contains("ReminderLevelEntity escalation = escalationCandidate;"),
                "the chosen level is frozen before the lambda closes over it: " + job);
        // The chosen level lands on the history row AND in the natural key - the key is what makes the
        // same (invoice, level) send once, so a Monday tick that already sent the second reminder does
        // not send it again while the invoice ages towards the final notice.
        assertTrue(job.contains("target.Level = escalation.Id;"), "the chosen level is written onto the history row: " + job);
        assertTrue(job.contains(".eq(\"Level\", keyLevel)"), "the level is part of the guard's natural key: " + job);
        // The guard gates the MAIL as well: it `continue`s before the send, in the same try.
        int existed = job.indexOf("existed++;", loop);
        assertTrue(guard < existed && existed < create && create < send, "an already-sent level skips the send too: " + job);
        // #7365 - the order the combined form's claim rests on. The recipient is resolved BEFORE
        // anything is written, so a row with nobody to mail leaves no history row saying a reminder
        // went out; and the send is the LAST act of the unit that writes the record, so a delivery
        // that fails rolls the record back and the next tick retries it, instead of leaving a record
        // the guard reads as "already sent" and skips for good.
        assertTrue(existed < recipient && recipient < create, "the recipient is resolved after the guard and before the write: " + job);
        int closesUnit = job.indexOf("});", create);
        int created = job.indexOf("created++;", loop);
        assertTrue(send < closesUnit && closesUnit < created, "the send rides the unit of work it writes the record in: " + job);
        assertTrue(job.contains("throw new IllegalStateException(reason, ex);"),
                "a failed delivery leaves the lambda unchecked, so the record it was about is rolled back: " + job);
        // Per-level wording: the message reads the level it is at.
        assertTrue(job.contains("escalation.Name") && job.contains("escalation.Wording"),
                "the message must be able to read the level's own text: " + job);
        // One row, one try, one failure count - the combined tick keeps the fail-soft shape of both.
        int tryOpens = job.indexOf("try {", loop);
        int catches = job.indexOf("} catch (Exception ex) {", loop);
        assertTrue(tryOpens < ladder && catches > send, "one try encloses the level lookup, the write and the send: " + job);
        assertTrue(job.indexOf("try {", tryOpens + 1) < 0 || job.indexOf("try {", tryOpens + 1) > catches,
                "no second try wraps only one half: " + job);
        assertTrue(job.contains("could not generate PaymentReminder from Invoice [{}] and mail it to [{}]"),
                "a failed row names both halves it could not complete: " + job);
        // ONE summary line (#7365): created and mailed are one number because they are one unit, and
        // `failed` counts rows - reported in a generate line AND a notify line, a tick with one bad row
        // read as two. The rows no level applied to keep their own line.
        assertTrue(job.contains("had passed no ReminderLevel threshold yet"), "the tick reports the rows no level applied to: " + job);
        assertTrue(job.contains("created and mailed [{}] PaymentReminder(s)"), "the tick reports what it created and mailed: " + job);
        assertTrue(!job.contains("mailed [{}] of [{}] matching Invoice row(s)") && !job.contains("sent++;"),
                "the combined tick does not count or report the two halves separately: " + job);
    }

    @Test
    void an_event_notification_keeps_its_relation_loads_and_attachment_render_inside_the_fail_soft_try() {
        // Issue #7290 (the single-record twin of #7233/#7278): the per-row try above covers a
        // SCHEDULE's notify branch. A notifications: entry (one record, no loop) had the identical gap
        // - only Mail.send sat inside the try, so a relation load or a broken .print template
        // propagated straight out of onMessage with NO stamp: the broker redelivers forever and the
        // record's outcome stays empty, exactly the silent state #7023 introduced the stamp to remove.
        String yaml = """
                name: billing
                entities:
                  - name: Customer
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: name,   type: string }
                      - { name: email,  type: string }
                      - { name: locale, type: string, length: 5 }
                  - name: Invoice
                    function: Document
                    fields:
                      - { name: id,              type: integer, primaryKey: true, generated: true }
                      - { name: dueDate,         type: date }
                      - { name: reminderOutcome, type: string, length: 128 }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: InvoiceItem
                    function: DocumentItem
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                notifications:
                  - name: invoiceIssued
                    event: { onCreate: Invoice }
                    to: Customer.email
                    subject: "Invoice {id} issued"
                    body: "Dear {Customer.name}, your invoice is attached."
                    attach: print
                    languageFrom: Customer.locale
                    outcome: reminderOutcome
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "billing.glue");

        String notification = codeOf("gen/events/billing/InvoiceIssuedNotification.java");
        int method = notification.indexOf("public void onMessage(String message) {");
        int tryOpens = notification.indexOf("try {", method);
        int load = notification.indexOf("new CustomerRepository().findById(entity.Customer)");
        int render = notification.indexOf("Print.render(\"Invoice\",");
        int send = notification.indexOf("Mail.sendAsApplication(");
        int catches = notification.indexOf("} catch (Exception ex) {");
        assertTrue(method > 0 && tryOpens > 0 && load > 0 && render > 0 && send > 0 && catches > 0, "got: " + notification);
        // The ordering is the whole fix: the try must open before the relation load.
        assertTrue(tryOpens < load, "the recipient's one-hop relation load runs inside the fail-soft try");
        assertTrue(load < render, "the attachment render follows the load, in the same try");
        assertTrue(render < send && send < catches, "render, then send, then the catch - one try encloses both");
        // Both outcome stamps survive: `sent` inside the try, `failed: <reason>` from the catch - so a
        // relation load or render failure is stamped on the record exactly as a bounced mailbox is.
        int stampSent = notification.indexOf("stampNotifyOutcome(entity.Id, null);");
        int stampFailed = notification.indexOf("stampNotifyOutcome(entity.Id, ex);");
        assertTrue(send < stampSent && stampSent < catches && catches < stampFailed,
                "both delivery outcomes are still stamped, got: " + notification);
    }

    @Test
    void a_recurring_template_schedule_keys_on_the_period_of_the_run() {
        // Issue #7106: the recurring-template family had no key to declare. A monthly bill generated
        // from a standing BillTemplate is a plain document with a `date` - no period column to name -
        // and the target carries no back-reference to the template either, so #7070's property-only
        // key was not expressible: `monthly-recurring-bills` run twice on the same day created three
        // more DRAFT invoices on sta. `run: month` keys on WHEN the tick fired, and stores nothing to
        // do it: the guard ranges over the very date this run writes, so a re-run on any day of the
        // month finds the invoice the 1st created.
        String yaml = """
                name: purchases
                entities:
                  - name: Supplier
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: BillTemplate
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: active, type: boolean }
                    relations:
                      - { name: Supplier, kind: manyToOne, to: Supplier }
                  - name: PurchaseInvoice
                    fields:
                      - { name: id,             type: integer, primaryKey: true, generated: true }
                      - { name: date,           type: date }
                      - { name: supplierNumber, type: string, length: 64 }
                    relations:
                      - { name: Supplier, kind: manyToOne, to: Supplier }
                schedules:
                  - name: monthly-recurring-bills
                    cron: "0 0 5 1 * ?"
                    entity: BillTemplate
                    where:
                      - { field: active, op: eq, value: true }
                    generate:
                      to: PurchaseInvoice
                      unique: [Supplier, supplierNumber, { run: month }]
                      map:
                        Supplier: Supplier
                      defaults:
                        date: now
                        supplierNumber: "RECURRING - awaiting invoice"
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "purchases.glue");

        String job = codeOf("gen/events/purchases/MonthlyRecurringBillsJob.java");
        assertTrue(job.contains(".PurchaseInvoiceRepository().findAll(Criteria.create()"), "the guard should query the TARGET");
        assertTrue(job.contains("Object keySupplier = entity.Supplier;") && job.contains(".eq(\"Supplier\", keySupplier)"),
                "the row half of the key reuses the map assignment's expression");
        // The period term: a RANGE over the date the run writes, built from that assignment's own
        // LocalDate.now() - which is what makes the period queried the period the row is dated into.
        assertTrue(
                job.contains(".between(\"Date\", java.time.LocalDate.now().withDayOfMonth(1),"
                        + " java.time.LocalDate.now().withDayOfMonth(1).plusMonths(1).minusDays(1))"),
                "the run's month renders as a range over the target's own date, needing no period column");
        // No storage was invented for the period - neither a hidden column on the document nor a ledger.
        assertFalse(job.contains("_period"), "a period-of-the-run key adds no column of its own");
        assertTrue(job.indexOf(".PurchaseInvoiceRepository().findAll(Criteria.create()") < job.indexOf(".PurchaseInvoiceEntity target ="),
                "the guard must run BEFORE the target is built");
    }

    @Test
    void process_trigger_on_update_with_a_guard_generates_a_suffixed_guarded_listener() {
        String yaml = """
                name: shipping
                entities:
                  - name: Shipment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: status, type: string }
                processes:
                  - name: Deliver
                    trigger: { onUpdate: Shipment, when: "status == 'SHIPPED'" }
                    steps:
                      - { name: handle, kind: serviceTask }
                      - { name: done,   kind: end }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "shipping.glue");

        String trigger = codeOf("gen/events/shipping/DeliverTrigger.java");
        assertTrue(trigger.contains("return \"intent-test-Shipment-Shipment-updated\""),
                "an onUpdate trigger should bind to the entity's -updated topic via destination()");
        assertTrue(trigger.contains("if (!(java.util.Objects.equals(entity.Status, \"SHIPPED\")))"),
                "the trigger should gate Process.start on the translated when-guard");
        assertTrue(trigger.contains("Process.start(\"Deliver\""), "the trigger should start the process when the guard holds");
    }

    @Test
    void rollup_generates_create_and_delete_listeners_that_recompute_the_parent_count() {
        String yaml = """
                name: library
                entities:
                  - name: Member
                    fields:
                      - { name: id,        type: integer, primaryKey: true, generated: true }
                      - { name: loanCount, type: integer }
                  - name: Loan
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: member, kind: manyToOne, to: Member }
                rollups:
                  - name: memberLoanCount
                    entity: Loan
                    via: member
                    field: loanCount
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "library.glue");

        String onCreate = codeOf("gen/events/library/LoanMemberRollupOnCreate.java");
        assertTrue(onCreate.contains("class LoanMemberRollupOnCreate implements MessageHandler"),
                "the create-side rollup listener should be generated");
        assertTrue(onCreate.contains("@Component") && onCreate.contains("return \"intent-test-Loan-Loan\""),
                "the create listener (self-describing @Component) binds the child's base topic via destination()");
        assertTrue(onCreate.contains("MemberEntity parent = parents.lockAndFind(entity.Member)"),
                "it should load the parent via the child's FK, under the parent's row lock (#9893)");
        assertTrue(
                onCreate.contains("new LoanRepository().totals(Criteria.create().eq(\"Member\", entity.Member), java.util.List.of())")
                        && onCreate.contains("int count = (int) totals.count();") && onCreate.contains("parent.LoanCount = count"),
                "it should recompute the count via a typed Criteria and write it to the parent counter");

        String onDelete = codeOf("gen/events/library/LoanMemberRollupOnDelete.java");
        assertTrue(onDelete.contains("@Component") && onDelete.contains("return \"intent-test-Loan-Loan-deleted\""),
                "the delete listener binds the child's -deleted topic via destination()");

        // A child moves between parents by an ordinary EDIT of its parent relation, so a count needs the
        // update handler too - without it the parent the loan was moved to never counted it (#6820).
        String onUpdate = contentOf("gen/events/library/LoanMemberRollupOnUpdate.java");
        assertTrue(onUpdate.contains("@Component") && onUpdate.contains("return \"intent-test-Loan-Loan-updated\""),
                "a count roll-up must also bind the child's -updated topic, so re-parenting recomputes the new parent");
        assertTrue(
                onUpdate.contains("new LoanRepository().totals(Criteria.create().eq(\"Member\", entity.Member), java.util.List.of())")
                        && onUpdate.contains("int count = (int) totals.count();") && onUpdate.contains("parent.LoanCount = count"),
                "the update listener recomputes exactly like the create one");
    }

    @Test
    void sum_rollup_with_capacity_maintains_balance_and_sets_status() {
        // A sum roll-up with `capacity` also keeps a `balance` field (= capacity - sum) and derives a
        // `status` relation: whenFull (>= capacity) / whenPartial (0 < sum < capacity). This is the
        // payment-settlement engine: Bill.paid = sum of its payments, Bill.balance = total - paid,
        // Bill.Status -> PAID / PARTIAL.
        String yaml = """
                name: billing
                entities:
                  - name: Bill
                    fields:
                      - { name: id,      type: integer, primaryKey: true, generated: true }
                      - { name: total,   type: decimal, precision: 18, scale: 2 }
                      - { name: paid,    type: decimal, precision: 18, scale: 2 }
                      - { name: balance, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Status, kind: manyToOne, to: BillStatus }
                  - name: BillStatus
                    kind: setting
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string,  required: true, length: 50 }
                  - name: BillPayment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
                rollups:
                  - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                      capacity: total, balance: balance, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "billing.glue");

        String onCreate = codeOf("gen/events/billing/BillPaymentBillRollupOnCreate.java");
        assertTrue(onCreate.contains("parent.Paid = sum"), "the sum roll-up should write the summed field");
        assertTrue(onCreate.contains("parent.Balance = capacity.subtract(sum)"),
                "with a capacity + balance, it should keep balance = capacity - sum");
        assertTrue(onCreate.contains("parent.Status = sum.compareTo(capacity) >= 0 ? 2 : 1"),
                "with a capacity + status, it should set the status relation to whenFull/whenPartial at the thresholds");
        // ...and lets go of it again (#7016): the status the roll-up displaces is remembered in a hidden
        // parent column and restored when the sum returns to zero - in every variant, since an
        // allocation amended to 0 or re-parented away is the same situation as a deleted one.
        assertTrue(contentOf("billing.model").contains("\"name\": \"DisplacedStatus\""),
                "the parent must carry the column remembering the status the roll-up displaced");
        for (String variant : java.util.List.of("OnCreate", "OnUpdate", "OnDelete", "OnRekey")) {
            String handler = codeOf("gen/events/billing/BillPaymentBillRollup" + variant + ".java");
            assertTrue(
                    handler.contains("parent.DisplacedStatus = parent.Status;") && handler.contains(
                            "} else if (parent.Status != null && (parent.Status.longValue() == 2L || parent.Status.longValue() == 1L)) {")
                            && handler.contains("parent.Status = parent.DisplacedStatus;")
                            && handler.contains("derived.put(\"DisplacedStatus\", null);"),
                    variant + " must snapshot the displaced status on the way in and restore it when the sum is back at zero");
        }
    }

    @Test
    void settlement_generates_on_payment_listener_and_on_invoice_delegate() {
        // A settlement auto-allocates a Payment across a Customer's open Invoices (oldest first) via the
        // InvoicePayment junction: an onPayment MessageHandler per bound payment event (create and
        // correction) + an onInvoice JavaDelegate (wired as a delegate: service task once the invoice is
        // payable).
        String yaml = """
                name: settle
                entities:
                  - name: Invoice
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: date,  type: date }
                      - { name: total, type: decimal, precision: 18, scale: 2 }
                      - { name: paid,  type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                      - { name: Status,   kind: manyToOne, to: InvoiceStatus }
                  - name: Payment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: date,   type: date }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: Customer
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string,  required: true, length: 100 }
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string,  required: true, length: 50 }
                  - name: InvoicePayment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                      - { name: Payment, kind: manyToOne, to: Payment, required: true }
                settlements:
                  - { name: autoSettle, junction: InvoicePayment, invoice: Invoice, payment: Payment,
                      amount: amount, total: total, paid: paid, pot: amount, order: date,
                      match: [Customer], status: Status, payableStatuses: [3, 4, 6] }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "settle.glue");

        String onPayment = codeOf("gen/events/settle/AutoSettleOnPayment.java");
        assertTrue(onPayment.contains("class AutoSettleOnPayment implements MessageHandler"),
                "the onPayment settlement listener should be generated");
        assertTrue(onPayment.contains("PaymentEntity payment = Json.parse(message, PaymentEntity.class)"),
                "it should deserialize the created payment from the event");
        assertTrue(onPayment.contains(".eq(\"Customer\", payment.Customer)"), "it should match invoices on the shared Customer");
        // Oldest first is a TOTAL order (#7556): same-day invoices fall back to creation order, never to
        // whatever order the database returns them in.
        assertTrue(onPayment.replaceAll("\\s+", "")
                            .contains(".orderByAsc(\"Date\").orderByAsc(\"Id\");"),
                "the open invoices should be ordered by date, then by key");
        assertTrue(onPayment.contains("s == 3 || s == 4 || s == 6"), "it should only allocate to invoices in a payable status");
        assertTrue(onPayment.contains("new InvoicePaymentRepository().save(row)"),
                "it should create allocation rows through the junction repository (never the generic Store)");
        assertTrue(onPayment.contains("return \"" + PROJECT + "-Payment-Payment\";"),
                "the create listener should bind the bare payment topic");
        // A create event is the FIRST word about a payment - it has nothing to release. A negative pot
        // on this handler means the event was DELAYED past a correction the updated handler already
        // allocated, and releasing on that stale payload would undo the correction (#6865).
        assertFalse(onPayment.contains("release(payment.Id, pot.negate())"),
                "the create listener must never release - the updated handler owns every shrink");

        // A payment corrected after it was booked - or created incomplete and completed later - must be
        // re-allocated, so the same recompute is bound to the payment's update event too (#6818).
        String onPaymentUpdated = contentOf("gen/events/settle/AutoSettleOnPaymentUpdated.java");
        assertTrue(onPaymentUpdated.contains("class AutoSettleOnPaymentUpdated implements MessageHandler"),
                "a second settlement listener should be generated for the payment's correction event");
        assertTrue(onPaymentUpdated.contains("return \"" + PROJECT + "-Payment-Payment-updated\";"),
                "it should bind the payment's update topic");
        assertTrue(onPaymentUpdated.contains("release(payment.Id, pot.negate())"),
                "a payment corrected below what it already covers should release the excess allocation");
        assertTrue(onPaymentUpdated.contains(".orderByDesc(\"Id\")") && onPaymentUpdated.contains("rows.delete(row)"),
                "the release should give back the newest allocations first, through the junction repository");
        // A derived write of the payment - its allocated roll-up moving because an allocation was
        // deleted by hand - is not a correction, and re-settling on it put the allocation straight back
        // (#7557). Only the pot and the match columns are a reason to re-allocate.
        assertTrue(
                codeOf("gen/events/settle/AutoSettleOnPaymentUpdated.java").contains(
                        "if (DerivedWrite.touchedNoneOf(message, \"Amount\", \"Customer\")) {"),
                "the correction listener must skip a derived write that moved neither the pot nor a match column");
        assertFalse(onPayment.contains("DerivedWrite"), "a create event is never a derived write");

        // A corrected MATCH column (the payment re-filed under another Customer) re-targets the whole
        // allocation: the payment's DAO publishes "-rekeyed" for the move (the match columns are
        // grouping keys) and this third handler releases everything and re-allocates from the STORE -
        // both re-key notices run the same store-driven recompute, so delivery order cannot matter
        // (#6864).
        String onPaymentRekeyed = contentOf("gen/events/settle/AutoSettleOnPaymentRekeyed.java");
        assertTrue(onPaymentRekeyed.contains("return \"" + PROJECT + "-Payment-Payment-rekeyed\";"),
                "the re-key listener should bind the payment's -rekeyed topic");
        assertTrue(onPaymentRekeyed.contains("new PaymentRepository().findById(payment.Id)"),
                "the re-key recompute must read the payment from the store, never trust the moved payload");
        assertTrue(onPaymentRekeyed.contains("release(payment.Id, allocated(payment.Id))"),
                "the re-key recompute must release the whole allocation before re-allocating");

        // Deleting the PAYMENT must take its allocation with it (#7061): the junction FK to the payment
        // is never a database constraint here, so without this handler the rows outlived the payment as
        // orphans and the invoice stayed PAID forever. Removing them through the junction repository is
        // what makes the paid roll-up recompute and the invoice relinquish PAID (#7022).
        String onPaymentDeleted = contentOf("gen/events/settle/AutoSettleOnPaymentDeleted.java");
        assertTrue(onPaymentDeleted.contains("class AutoSettleOnPaymentDeleted implements MessageHandler"),
                "a cleanup listener should be generated for the payment's delete event");
        assertTrue(onPaymentDeleted.contains("return \"" + PROJECT + "-Payment-Payment-deleted\";"),
                "it should bind the payment's delete topic");
        assertTrue(onPaymentDeleted.contains(".eq(\"Payment\", payment.Id)") && onPaymentDeleted.contains("rows.delete(row)"),
                "it should delete every allocation row of that payment through the junction repository");
        assertTrue(onPaymentDeleted.contains(".orderByDesc(\"Id\")"), "the allocations should be given back newest first");

        String onInvoice = codeOf("gen/events/settle/AutoSettleOnInvoice.java");
        assertTrue(onInvoice.contains("class AutoSettleOnInvoice implements JavaDelegate"),
                "the onInvoice settlement delegate should be generated");
        assertTrue(onInvoice.contains("new PaymentRepository().findAll") && onInvoice.contains(".eq(\"Customer\", invoice.Customer)"),
                "it should pull the customer's payments matching on the shared Customer");
        assertTrue(onInvoice.replaceAll("\\s+", "")
                            .contains(".orderByAsc(\"Date\").orderByAsc(\"Id\");"),
                "the customer's payments should be drawn by date, then by key");
        // The delegate is an async step that runs after the invoice became payable, so the invoice can be
        // retired (voided) before it runs: it must apply the same payable-status test as the payment
        // side, or it settles a VOIDED invoice (#7668).
        assertTrue(onInvoice.contains("Integer s = invoice.Status;") && onInvoice.contains("s == 3 || s == 4 || s == 6"),
                "the onInvoice delegate should only settle an invoice still in a payable status");
        assertTrue(onInvoice.contains("invoices.lockForUpdate(invoiceId)") && onInvoice.contains("UnitOfWork.callRetryingDeadlock"),
                "the pull should run as one unit under a lock on the invoice, so two settlements never spend one open amount twice");

        // A total that grows after the invoice became payable is settled from the money on account
        // (#8489): a derived write of the TOTAL re-runs the same pull. The paid roll-up's own write - a
        // hand-deleted allocation - moves the paid column only and must not put the allocation back.
        String onInvoiceUpdated = codeOf("gen/events/settle/AutoSettleOnInvoiceUpdated.java");
        assertTrue(onInvoiceUpdated.contains("return \"" + PROJECT + "-Invoice-Invoice-updated\";"),
                "the growth listener should bind the invoice's update topic");
        assertTrue(onInvoiceUpdated.contains("if (written == null || !written.contains(\"Total\")) {"),
                "only a derived write of the total should re-settle the invoice");
        assertTrue(onInvoiceUpdated.contains("AutoSettleOnInvoice.settle(invoice.Id)"),
                "the growth listener should run the very pull the on-invoice delegate runs");

        // An invoice re-filed under another Customer gives back the allocations of payments that no
        // longer match it and is settled from the new customer's money on account (#8964) - the
        // invoice-side mirror of the payment's re-key handler.
        String onInvoiceRekeyed = codeOf("gen/events/settle/AutoSettleOnInvoiceRekeyed.java");
        assertTrue(onInvoiceRekeyed.contains("return \"" + PROJECT + "-Invoice-Invoice-rekeyed\";"),
                "the invoice re-key listener should bind the invoice's -rekeyed topic");
        assertTrue(onInvoiceRekeyed.contains(".eq(\"Customer\", invoice.Customer)") && onInvoiceRekeyed.contains("rows.delete(row)"),
                "it should release the allocations whose payment no longer matches the invoice as stored");
        assertTrue(onInvoiceRekeyed.contains("AutoSettleOnInvoice.settle(invoice.Id)"),
                "it should re-settle through the very pull the on-invoice delegate runs");

        // What an invoice can still take is re-summed from its allocation ROWS - the rows the capacity
        // guard counts - never read off the paid roll-up column, which lags them (#7559). Sized from the
        // column, a payment event racing the roll-up asked for more than the guard allows and failed.
        for (String handler : List.of(onPayment, onPaymentUpdated, onInvoice)) {
            String code = stripComments(handler);
            assertTrue(code.contains(".eq(\"Invoice\", invoice.Id)"), "the open amount should be summed from the invoice's rows");
            assertFalse(code.contains("invoice.Paid"), "the open amount must not be read off the lagging paid column");
        }
    }

    @Test
    void process_trigger_business_key_uses_the_flagged_field_not_the_primary_key() {
        // The trigger flags `orderNumber` as the business key; the listener must still LOAD the entity
        // by its primary key (findById), but start the process with the flagged field as the BPM
        // business key - so it is correlatable by the domain identifier, not the surrogate id.
        String yaml = """
                name: orders
                entities:
                  - name: SalesOrder
                    fields:
                      - { name: id,          type: integer, primaryKey: true, generated: true }
                      - { name: orderNumber, type: string }
                processes:
                  - name: Approve
                    trigger: { onCreate: SalesOrder, businessKey: orderNumber }
                    steps:
                      - { name: review, kind: serviceTask }
                      - { name: done,   kind: end }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "orders.glue");

        String trigger = codeOf("gen/events/orders/ApproveTrigger.java");
        assertTrue(trigger.contains("repository.findById(created.Id)"), "the listener must still load the entity by its primary key");
        assertTrue(trigger.contains("String businessKey = String.valueOf(entity.OrderNumber);"),
                "the BPM business key must be the flagged field (OrderNumber), not the primary key");
        assertTrue(trigger.contains("Process.start(\"Approve\", businessKey,"),
                "the started process should receive the resolved business key as the second argument");
    }

    @Test
    void process_trigger_business_key_strategy_timestamp_mints_and_persists_the_field() {
        // businessKeyStrategy: timestamp -> the listener mints a yyyyMMddHHmmss value into the (blank)
        // number field, persists it via the existing update, and uses it as the business key.
        String yaml = """
                name: orders
                entities:
                  - name: SalesOrder
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                processes:
                  - name: Approve
                    trigger: { onCreate: SalesOrder, businessKey: number, businessKeyStrategy: timestamp }
                    steps:
                      - { name: review, kind: serviceTask }
                      - { name: done,   kind: end }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "orders.glue");

        String trigger = codeOf("gen/events/orders/ApproveTrigger.java");
        assertTrue(trigger.contains("repository.findById(created.Id)"), "the listener must still load the entity by its primary key");
        assertTrue(
                trigger.contains("if (entity.Number == null || entity.Number.isBlank())")
                        && trigger.contains("DateTimeFormatter.ofPattern(\"yyyyMMddHHmmss\")"),
                "a timestamp strategy should mint a yyyyMMddHHmmss value into the flagged field when blank");
        assertTrue(trigger.contains("String businessKey = String.valueOf(entity.Number);"),
                "the business key must be the minted number field");
        // Targeted single-column writes, never a full-row update: a stale snapshot merge would revert
        // concurrent writes (the ProcessId write-back race). No event either - a system write.
        assertTrue(trigger.contains("repository.updateProperty(entity.Id, \"Number\", entity.Number)"),
                "the minted number must be persisted via its own targeted single-column update");
        // The instance is started WITH the minted key, so storing it must PRECEDE the start: a failure
        // afterwards would leave a running instance correlated on a key the record does not carry.
        assertTrue(trigger.indexOf("repository.updateProperty(entity.Id, \"Number\"") < trigger.indexOf("Process.start("),
                "the minted business key must be persisted before the process is started");
        assertFalse(trigger.contains("updateWithoutEvent"),
                "the trigger must not merge its stale full-row snapshot back (the ProcessId write-back race)");
    }

    @Test
    void calculated_action_stub_is_scaffolded_under_custom_and_preserved() {
        // A calculatedAction names a class the generated repository will call. Until it exists the
        // whole client-Java batch fails to compile - one declared boundary taking every module's beans
        // down - so Generate hands the developer the file, exactly as a bare service task does.
        writeIntent("""
                name: orders
                entities:
                  - name: Order
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, calculatedActionOnCreate: OrderNumberAction }
                      - { name: score,  type: integer, calculatedActionOnUpdate: shared.rating.ScoreAction }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        assertTrue(resource("custom/OrderNumberAction.java").exists(), "a named calculated action should scaffold a custom/ Java stub");
        String stub = codeOf("custom/OrderNumberAction.java");
        assertTrue(stub.contains("package custom;") && stub.contains("class OrderNumberAction implements CalculatedField<Object, String>"),
                "the stub should implement the SDK contract, returning the field's type");
        // contentOf, not codeOf: the stub names its field in the scaffolded javadoc, so the prose is
        // exactly what is being asserted.
        assertTrue(contentOf("custom/OrderNumberAction.java").contains("Order.number"), "the stub should say which field it computes");
        assertFalse(stub.contains("System.out") || stub.contains("System.err"), "the scaffolded stub must never print to stdout/stderr");

        // An action in somebody else's package is somebody else's compilation unit - scaffolding it
        // here would collide on the binary name and fail the whole registry-wide batch.
        assertFalse(resource("custom/ScoreAction.java").exists(), "an action outside custom/ must not be scaffolded");
        assertFalse(resource("custom/shared/rating/ScoreAction.java").exists(), "an action outside custom/ must not be scaffolded");

        // The developer implements it; regeneration must NOT overwrite it.
        writeProjectFile("custom/OrderNumberAction.java", """
                package custom;
                import org.eclipse.dirigible.sdk.component.Component;
                import org.eclipse.dirigible.sdk.db.CalculatedField;
                @Component
                public class OrderNumberAction implements CalculatedField<Object, String> {
                    public String calculate(Object entity) { return "MY IMPLEMENTATION"; }
                }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        assertTrue(codeOf("custom/OrderNumberAction.java").contains("MY IMPLEMENTATION"),
                "the developer's calculated action must be preserved across regeneration");
    }

    @Test
    void process_trigger_records_the_process_id_first_and_cancels_the_instance_when_it_cannot() {
        // The guard against starting a second instance IS the stamp, so the write-back is the only step
        // allowed to follow the start - and if it does not land, the instance is cancelled rather than
        // left running with nothing pointing at it (issue #6815). The stamp is PER PROCESS (issue
        // #6862): one ProcessId cannot say WHICH process ran, and reading it as "some process ran"
        // silently skipped every follow-up flow on a record an earlier flow had already stamped.
        String yaml = """
                name: orders
                entities:
                  - name: Customer
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesOrder
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: total,    type: decimal }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                processes:
                  - name: Approve
                    trigger: { onCreate: SalesOrder }
                    steps:
                      - { name: review, kind: serviceTask }
                      - { name: done,   kind: end }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "orders.glue");

        String trigger = contentOf("gen/events/orders/ApproveTrigger.java");
        // Every process variable rides the START payload - all of them are known beforehand, so there is
        // no post-start setVariable that could fail (or, for a process without a wait state, run against
        // an instance that already finished inside Process.start).
        assertTrue(trigger.contains("variables.put(\"__entityUrl\",") && trigger.contains("variables.put(\"__entityId\", entity.Id)"),
                "the entity locators must be seeded as start-payload variables");
        assertTrue(
                trigger.contains("variables.put(\"__CustomerEntityUrl\",") && trigger.contains("variables.put(\"__CustomerEntityLabel\","),
                "the FK locators must be seeded as start-payload variables too");
        assertTrue(trigger.contains("Process.start(\"Approve\", businessKey, Json.stringify(variables))"),
                "the start must carry the whole variable map");
        assertFalse(trigger.contains("Process.setVariable("), "no process variable may be set after the start");
        // The write-back is a TARGETED single-column write, so it keeps the entity's bookkeeping (the
        // change trail, the stored label) while touching nothing else on the row. It is the generated
        // repository that must not be able to REFUSE it - asserted where those gates are emitted.
        assertTrue(trigger.contains("ProcessStamps.idFor(entity.ProcessIds, \"Approve\")"),
                "the at-most-once guard must ask whether THIS process ran for the record, not whether any did");
        // Both columns in ONE targeted write: the per-process stamp is the guard, ProcessId is what the
        // UI correlates tasks on, and a record carrying one without the other is either invisible to the
        // UI or blocked from ever starting the flow again. Two writes could leave exactly that behind.
        assertTrue(
                trigger.contains("stamped.put(\"ProcessIds\", ProcessStamps.with(")
                        && trigger.contains("stamped.put(\"ProcessId\", processId)")
                        && trigger.contains("repository.updateProperties(entity.Id, stamped)"),
                "both process columns must be persisted through one targeted write");
        assertFalse(trigger.contains("repository.updateProperty(entity.Id, \"ProcessId\", processId)"),
                "the two process columns must not be written one at a time");
        // A swallowed start (the platform logs and returns null) must not be recorded as a ProcessId.
        assertTrue(trigger.contains("if (processId == null)"), "a failed start must be reported, not written back as a null ProcessId");
        // Nothing points at the instance in either failure mode - the row is gone, or the write threw.
        assertTrue(trigger.contains("Process.cancel(processId,"), "an unrecorded instance must be cancelled");
        assertTrue(trigger.contains("cancelStarted(processId);") && trigger.contains("throw e;"),
                "the write-back failure must cancel the instance and re-throw");
    }

    @Test
    void service_task_handler_stub_is_scaffolded_under_custom_and_preserved() {
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        // notifyCustomer has no `call`, so a Java JavaDelegate stub is scaffolded under custom/.
        assertTrue(resource("custom/NotifyCustomer.java").exists(), "a no-call service task should scaffold a custom/ Java stub");
        String stub = codeOf("custom/NotifyCustomer.java");
        assertTrue(stub.contains("package custom;") && stub.contains("class NotifyCustomer implements JavaDelegate"),
                "the stub should be a custom-package JavaDelegate");
        // A generated class is read as house style, so the stub logs through the SDK logger - it never
        // prints.
        assertTrue(stub.contains("Logging.getLogger(\"custom.NotifyCustomer\")") && stub.contains(
                "LOG.info(\"The {} step of the {} process ran (stub - not implemented yet)\", \"notifyCustomer\", \"OrderApproval\");"),
                "the stub should log a default message through the SDK logger");
        assertFalse(stub.contains("System.out") || stub.contains("System.err"), "the scaffolded stub must never print to stdout/stderr");

        // The developer implements it; regeneration must NOT overwrite it.
        writeProjectFile("custom/NotifyCustomer.java", """
                package custom;
                import org.flowable.engine.delegate.DelegateExecution;
                import org.flowable.engine.delegate.JavaDelegate;
                public class NotifyCustomer implements JavaDelegate {
                    public void execute(DelegateExecution execution) { /* MY IMPLEMENTATION */ }
                }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        // contentOf, not codeOf: preservation is about the developer's FILE, and their marker is a comment.
        assertTrue(contentOf("custom/NotifyCustomer.java").contains("MY IMPLEMENTATION"),
                "the developer's service-task handler must be preserved across regeneration");
    }

    @Test
    void a_hand_edited_print_template_is_preserved_across_regeneration() {
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        // A fresh project gets the scaffold: the minimal, model-derived starting point.
        String printPath = "doc/Templates/Order/Print/en/standard.print";
        String scaffold = contentOf(printPath);
        assertTrue(scaffold.contains("<document") && scaffold.contains("<table source=\"items\">"),
                "the first Generate must scaffold the standard print template, got: " + scaffold);

        // The developer hand-improves it. A printed invoice is a formatted/audited artifact - the
        // scaffold is a customization point (like the CMS seeding, which is create-if-absent), so a
        // regeneration must leave the authored template BYTE-IDENTICAL, never re-emit over it.
        String authored = "<document id=\"authored\"><page><section><field label=\"N\">{{document.Id}}</field></section></page></document>";
        writeProjectFile(printPath, authored);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        assertEquals(authored, contentOf(printPath), "an authored print template must survive regeneration byte-identical");
    }

    @Test
    void generating_the_events_template_preserves_the_full_stack_gen_output() {
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        // Full-stack (DAO) generation writes the repository under gen/orders.
        generateFromModel("template-application-dao-java/template/template.js", "orders.model");
        assertTrue(resource("gen/orders/data/order/OrderRepository.java").exists(),
                "the DAO template should generate the repository under gen/orders");
        // The create event travels WITH the write: the repository hands its topic to save(), which
        // records the event in the tenant's outbox inside the insert's own transaction instead of
        // publishing after the commit (issue #6816). Serialization is still the java.time-aware SDK
        // helper - applied by the platform now, rather than pasted into every generated repository.
        String repository = contentOf("gen/orders/data/order/OrderRepository.java");
        assertTrue(repository.contains("super.save(entity, \""), "the repository should hand its create topic to the write");
        assertFalse(repository.contains("new Gson()"), "the repository must not use a bare Gson (fails on java.time fields)");
        // Generating the glue template must clean only gen/events, not gen/<modelName> - so the
        // full-stack output survives (the reported bug was the events generation wiping gen/orders).
        generateFromModel("template-application-events-java/template/template.js", "orders.glue");
        assertTrue(resource("gen/orders/data/order/OrderRepository.java").exists(),
                "generating the glue template must not delete the full-stack gen/orders output");
        assertTrue(resource("gen/events/orders/OrderApprovalTrigger.java").exists(), "the glue template should still produce gen/events");

        // The snapshot delegate resolves its render language per record (OrderCopy declares
        // languageFrom: customer.locale): it loads the document, follows the Customer FK, reads the
        // locale, and falls back to the first entry of the tenant-resolved application language set
        // when the chain is null or blank - the language is never hardcoded into the delegate.
        String snapshotGenerator = codeOf("gen/events/orders/OrderSnapshotGenerator.java");
        assertTrue(snapshotGenerator.contains("OrderEntity document = new OrderRepository().findById(id);"),
                "languageFrom must load the master document, got: " + snapshotGenerator);
        assertTrue(snapshotGenerator.contains("new CustomerRepository().findById(document.Customer)"),
                "languageFrom must follow the master's Customer FK to the language source");
        assertTrue(snapshotGenerator.contains("languageSource.Locale"), "the language must be read off the customer's locale");
        assertTrue(snapshotGenerator.contains("org.eclipse.dirigible.sdk.print.Print.defaultLanguage()"),
                "a null/blank locale must fall back to the application language set at mint time");
        assertTrue(snapshotGenerator.contains("Print.render(\"Order\", language,"),
                "the render must use the resolved language, not a literal");

        // The declarative fileName pattern (#6899): a date rendered in the authored format and a
        // one-hop relation read off the document, every interpolated value sanitized by the SDK so
        // business data can never produce a name the CMS would reject - and the version appended,
        // because two copies of the same document must not share a name.
        assertTrue(snapshotGenerator.contains("new CustomerRepository().findById(document.Customer)"),
                "the fileName's relation hop must be loaded off the document, got: " + snapshotGenerator);
        assertTrue(snapshotGenerator.contains("org.eclipse.dirigible.sdk.print.FileNames.part(document.OrderDate, \"yyyyMMdd\")"),
                "the :pattern modifier must reach the SDK date formatter, got: " + snapshotGenerator);
        assertTrue(snapshotGenerator.contains("FileNames.part((customer == null ? null : customer.Name))"),
                "the relation hop must read the loaded local, got: " + snapshotGenerator);
        assertTrue(snapshotGenerator.contains("+ \"_v\" + version + \".pdf\""),
                "a pattern that does not place {Version} itself must get the version suffix, got: " + snapshotGenerator);
        assertFalse(snapshotGenerator.contains("\"Order \" + id + \" v\""),
                "the old hardcoded primary-key name must be gone, got: " + snapshotGenerator);
    }

    @Test
    void harmonia_form_page_generates_the_depends_on_runtime() {
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        // The Harmonia full-stack template renders the dependsOn attributes into Order's document page
        // (Order has the header-items layout): an Alpine watcher on the trigger plus one
        // applyDependsOn method per dependent header property.
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "orders.model");
        String documentPage = contentOf("gen/orders/js/components/pages/Order/OrderDocumentPage.js");
        assertTrue(documentPage.contains("$watch('form.Customer'"), "the document page should watch the trigger property");
        assertTrue(documentPage.contains("applyDependsOnCountry"), "the Country dropdown should get a dependsOn refresh method");
        assertTrue(documentPage.contains("applyDependsOnCreditSnapshot"), "the creditSnapshot scalar should get an auto-populate method");
        assertTrue(documentPage.contains("conditions: [{ propertyName: 'Id', operator: 'EQ'"),
                "the dropdown refresh should POST the /search EQ filter on the defaulted filterBy");
        assertTrue(documentPage.contains("CustomerController/' + encodeURIComponent(value)"),
                "the trigger's selected record should be loaded from its own controller URL");
        // Print always renders LIVE (the #6359 stored-copy redirect was removed): the Print button
        // runs the dynamic flow unconditionally - fetch the CMS languages, one prints directly,
        // several pop the picker. The stored issued copy is served by the read-only Snapshot panel
        // (per-version Open + Download), not by the Print button.
        assertFalse(documentPage.contains("storedSnapshot") || documentPage.contains("openStoredSnapshot"),
                "the Print button must not redirect to a stored copy - it always renders live");
        // The flow itself lives in the shared shell runtime (printActions.js, #7755): the page spreads it
        // into its Alpine data with its entity and feeder, and the runtime fetches the CMS languages and
        // the layouts of the chosen one.
        assertTrue(
                documentPage.contains("...printActions({ entity: 'Order', feeder: '/services/java/" + PROJECT
                        + "/gen/events/orders/OrderPrintFeeder/' })"),
                "the document page must spread the shared print actions with its entity and feeder, got: " + documentPage);
        String printActions = shellScript("components/printActions.js");
        assertTrue(
                printActions.contains("'/services/print/' + encodeURIComponent(options.entity)")
                        && printActions.contains("base + '/languages'") && printActions.contains("base + '/templates?lang='"),
                "the shared print runtime should fetch the CMS languages and the layouts of the chosen one, got: " + printActions);
        assertTrue(
                printActions.contains("this.printLanguages.length > 1 || this.printLayouts.filter((t) => t.kind === 'tenant').length > 1"),
                "the shared print runtime should ask only when there is a real choice of language or tenant layout");
        // The child is registered as a READ-ONLY files def - that flag is what identifies it as a
        // Snapshot rather than a user-uploaded Attachment, and what gives its rows the per-version
        // inline Open action next to Download.
        String copyRegister = contentOf("gen/orders/js/components/pages/Order/OrderCopy.detail.js");
        assertTrue(copyRegister.contains("files: { readOnly: true }"),
                "a function: Snapshot child must register as a read-only files def, got: " + copyRegister);

        // Detail-panel children open in the shared iframe DIALOG, never a main-pane navigation - a
        // navigation would discard the master form's unsaved edits (observed live: fill a record,
        // add a child, come back to empty fields). The register therefore carries no returnTo
        // route, and the generated form page reports a dialog-mode EDIT save to the opener.
        assertFalse(copyRegister.contains("returnTo"),
                "detail rows open in a dialog - the register must not carry a main-pane return route");
        String customerFormPage = contentOf("gen/orders/js/components/pages/Customer/CustomerFormPage.js");
        assertTrue(customerFormPage.contains("this.emitSaved(this.id)"),
                "a dialog-mode edit save must report to the opener instead of navigating the iframe to a list");
        String documentView = contentOf("gen/orders/views/Order/Order-document.html");
        assertTrue(documentView.contains("openHref(row)"),
                "the files panel rows must offer the inline Open action for stored snapshot versions");

        // A detail's parent FK is context-locked, never a free dropdown: the detail is created and
        // edited from its master's panel, which names the FK in the URL, so the form shows the
        // parent's label read-only. A free dropdown there would let the record be re-pointed
        // mid-flow; free selection survives only where nothing implies the parent.
        String itemForm = contentOf("gen/orders/views/Order/OrderItem-form.html");
        assertTrue(itemForm.contains("isContextLocked('Order')"), "the composition-parent FK must render context-aware, got: " + itemForm);
        assertTrue(itemForm.contains("contextLabel(form.Order, optionsOrder)"),
                "a context-locked parent must render the referenced record's label read-only");
        assertTrue(itemForm.contains("<template x-if=\"!isContextLocked('Order') &amp;&amp; !readRefused("),
                "the parent combobox must be confined to the un-implied branch");
        assertTrue(itemForm.contains("f_Quantity\""), "the detail's own fields still render as inputs");

        // The generic item-dialog machinery is model-independent but must be present for line items.
        assertTrue(documentPage.contains("applyDraftDependsOn") && documentPage.contains("dialogOptionsFor"),
                "the item dialog should carry the metadata-driven dependsOn machinery");
        // Header-mediated Depends-On (#6358): the line's creditSnapshot is driven off the HEADER's
        // Customer, so the page watches the header form for it and applies the defaults to the draft.
        assertTrue(documentPage.contains("applyHeaderDependsOnToDraft"),
                "the document page should carry the header-mediated dependsOn application");
        assertTrue(documentPage.contains("dependsOn.header"),
                "the draft machinery should separate header-mediated columns from row-triggered ones");
        String detailRegister = contentOf("gen/orders/js/components/pages/Order/OrderItem.detail.js");
        assertTrue(detailRegister.contains("header: true"),
                "the item column metadata should flag the header-mediated trigger, got: " + detailRegister);
    }

    /**
     * A City picker narrowed by the Country and, when one is picked, by the Region (#9619): the form,
     * the document header and the line dialog read every trigger, each with its own lookup URL, and the
     * one-trigger Region picker keeps the code it had. The behaviour is driven in a browser by
     * {@code DependsOnSeveralTriggersHarmoniaIT}.
     */
    @Test
    void harmonia_pages_narrow_a_picker_by_every_trigger_it_lists() {
        // The three pickers as they stand under an entity's `relations:`.
        String places =
                """
                              - { name: Country, kind: manyToOne, to: Country }
                              - { name: Region, kind: manyToOne, to: Region, dependsOn: { relation: Country, filterBy: Country } }
                              - { name: City, kind: manyToOne, to: City, dependsOn: [{ relation: Country, filterBy: Country }, { relation: Region, filterBy: Region }] }
                        """;
        writeIntent("""
                name: places
                entities:
                  - name: Country
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 60 }
                  - name: Region
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 60 }
                    relations:
                      - { name: Country, kind: manyToOne, to: Country }
                  - name: City
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 60 }
                    relations:
                      - { name: Country, kind: manyToOne, to: Country }
                      - { name: Region, kind: manyToOne, to: Region }
                  - name: Address
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                """ + places + """
                  - name: Trip
                    function: Document
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                """ + places + """
                  - name: TripStop
                    function: DocumentItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Trip, kind: manyToOne, to: Trip, composition: true, required: true }
                """ + places);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "places.model");

        String triggers = "[{ property: 'Country', url: '/services/java/" + PROJECT + "/gen/places/api/";
        String regionTrigger = "RegionController', valueFrom: 'Id', filterBy: 'Region' }]";
        for (String page : List.of("Address/AddressFormPage.js", "Trip/TripDocumentPage.js")) {
            String source = contentOf("gen/places/js/components/pages/" + page);
            assertTrue(source.contains("this.dependsOnConditions(this.form, " + triggers) && source.contains(regionTrigger),
                    page + " should narrow City by both triggers, got: " + source);
            assertTrue(source.contains("conditions: [...narrowing],"), page + " should read City's page under the narrowing");
            assertTrue(source.contains("conditions: [{ propertyName: 'Country', operator: 'EQ', value: from }],"),
                    page + " should keep the one-trigger narrowing of Region");
        }
        String stops = contentOf("gen/places/js/components/pages/Trip/TripStop.detail.js");
        assertTrue(stops.contains("triggers: " + triggers) && stops.contains(regionTrigger),
                "the line dialog's City column should list both triggers, got: " + stops);
    }

    @Test
    void an_authored_default_is_escaped_into_the_item_dialog_seed() {
        // #7207: the seed for a new line was interpolated into a JavaScript string literal verbatim,
        // so an authored apostrophe ended the literal and the whole register was a syntax error - the
        // page failed to load entirely, rather than one field mis-seeding. Sibling of #7154, which
        // fixed the same interpolation one language over (the repository's Java literal).
        writeIntent("""
                name: registers
                entities:
                  - name: Ticket
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: issued, type: date }
                    relations:
                      - { name: lines, kind: oneToMany, to: TicketLine }

                  - name: TicketLine
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: copy,     type: string,  length: 40, defaultValue: "Owner's copy" }
                      - { name: path,     type: string,  length: 40, defaultValue: 'C:\\tmp' }
                      - { name: quantity, type: integer, defaultValue: 1 }
                      - { name: billable, type: boolean, defaultValue: true }
                      - { name: stage,    type: string,  length: 20, defaultValue: DRAFT }
                    relations:
                      - { name: ticket, kind: manyToOne, to: Ticket, composition: true }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "registers.model");
        String detailRegister = contentOf("gen/registers/js/components/pages/Ticket/TicketLine.detail.js");

        // The seed keeps the shape the draft holds - a checkbox a real boolean, a numeric column a
        // real number, everything else a string...
        assertTrue(detailRegister.contains(", def: true"), "a boolean default must seed a real boolean, got: " + detailRegister);
        assertTrue(detailRegister.contains(", def: 1"), "a numeric default must seed a real number, got: " + detailRegister);
        assertTrue(detailRegister.contains(", def: 'DRAFT'"), "a string default must seed a quoted string, got: " + detailRegister);
        // ...and a value carrying the apostrophe that delimits it is escaped into the literal instead
        // of ending it.
        assertTrue(detailRegister.contains(", def: 'Owner\\'s copy'"),
                "a default carrying the apostrophe that delimits the seed must be escaped into it, got: " + detailRegister);
        assertTrue(detailRegister.contains(", def: 'C:\\\\tmp'"),
                "a default carrying a backslash must be escaped into the seed, got: " + detailRegister);
    }

    @Test
    void an_authored_label_is_escaped_into_every_harmonia_interpolation() {
        // #7294: the authored field `label:` (#6424, widgetLabel) reached the Harmonia form's T()
        // fallback argument and the master/list/item-dialog column literals verbatim, so an
        // apostrophe ("Owner's copy") closed the literal early and blanked the whole generated
        // page - the #7207 class, one authored property (label) over from the seeded default.
        writeIntent("""
                name: labels
                entities:
                  - name: Badge
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string, length: 200, label: "Owner's copy" }
                    relations:
                      - { name: lines, kind: oneToMany, to: BadgeLine }

                  - name: BadgeLine
                    fields:
                      - { name: id,  type: integer, primaryKey: true, generated: true }
                      - { name: tag, type: string,   length: 40, label: "Reviewer's note" }
                    relations:
                      - { name: badge, kind: manyToOne, to: Badge, composition: true }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "labels.model");

        // The reused manage form's T() fallback argument - the raw apostrophe would end the JS
        // string literal inside the Alpine x-text expression, throwing at evaluation and aborting
        // the walk of the enclosing element (the harmonia-ui guide's task-form rule, never applied
        // to the entity views).
        String badgeForm = contentOf("gen/labels/views/Badge/Badge-form.html");
        assertTrue(badgeForm.contains("'Owner\\'s copy'"),
                "the form's T() fallback must escape the apostrophe in the authored label, got: " + badgeForm);
        assertFalse(badgeForm.contains("'Owner's copy'"),
                "the raw unescaped apostrophe must never reach the generated form, got: " + badgeForm);

        // The list page's column literal (Badge owns a oneToMany, so it generates as a MASTER, which
        // browses on the manage list) - a raw apostrophe here is a syntax error in the whole file.
        String badgeListPage = contentOf("gen/labels/js/components/pages/Badge/BadgeManageListPage.js");
        assertTrue(badgeListPage.contains("label: 'Owner\\'s copy'"),
                "the list page's column label literal must escape the apostrophe, got: " + badgeListPage);

        // The item dialog's column metadata (detail-register), the sibling #7152/#7255 already
        // escape the seeded DEFAULT for.
        String badgeLineRegister = contentOf("gen/labels/js/components/pages/Badge/BadgeLine.detail.js");
        assertTrue(badgeLineRegister.contains("label: 'Reviewer\\'s note'"),
                "the item dialog's column label literal must escape the apostrophe, got: " + badgeLineRegister);
    }

    @Test
    void report_widget_generates_the_kpi_block_and_replaces_entity_tiles() {
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        // The .report carries the resolved widget block: authored expressions became column aliases,
        // the `now` token stays symbolic (resolved client-side, type-aware via the bucket).
        String monthly = contentOf("OrdersByMonth.report");
        assertTrue(monthly.contains("\"kind\": \"value\""), "the value widget should carry its kind");
        assertTrue(monthly.contains("\"valueColumn\": \"Sum Total\""), "value should resolve to the measure column's alias");
        assertTrue(monthly.contains("\"valueType\": \"DECIMAL\""), "the value column type should ride along");
        assertTrue(monthly.contains("\"label\": \"Revenue (this month)\""), "the widget label should be carried");
        assertTrue(monthly.contains("\"bucket\": \"month\""), "a month(x) pin should carry its bucket kind");
        assertTrue(monthly.contains("\"token\": \"now\""), "the now pin should stay a symbolic token");
        assertTrue(monthly.contains("\"column\": \"Month Order Date\""), "the pin should resolve to the dimension column's alias");
        String bigItems = contentOf("BigOrderItems.report");
        assertTrue(bigItems.contains("\"kind\": \"count\""), "the count widget should carry its kind");
        assertTrue(bigItems.contains("\"icon\": \"alert-triangle\""), "the widget icon should be carried");
        // An un-aggregated report has no count column: one of its rows IS one record, so the tile
        // keeps the count endpoint.
        assertFalse(bigItems.contains("\"countColumn\""), "an un-aggregated count widget must not name a count column");
        // An aggregating one names the count(*) measure's own column, which the dashboard SUMS - the
        // row count there is the number of groups (#7102).
        String byCustomer = contentOf("OrdersByCustomer.report");
        assertTrue(byCustomer.contains("\"kind\": \"count\""), "the count widget should carry its kind");
        assertTrue(byCustomer.contains("\"countColumn\": \"Count\""), "a count over an aggregating report should name the count(*) column");

        // The .model root carries the custom widgets. (The per-entity count tiles are now suppressed
        // by the shell template itself when widgets are declared - the old `dashboardKpis` flag was
        // dropped in #6136 - so that suppression is asserted on the generated dashboard below.)
        String model = contentOf("orders.model");
        assertTrue(model.contains("\"widgetSystemHealth\""), "the custom kpi widget should land on the .model root with its tId");
        assertTrue(model.contains("\"kind\": \"page\""), "the custom page widget should carry its kind");

        generateFromModel("template-application-ui-harmonia-java/template/template.js", "orders.model");
        String dashboard = contentOf("gen/orders/js/components/pages/dashboardPage.js");
        // Per-entity count tiles were removed entirely in #6136 (the dashboard no longer bakes an
        // `entities` array); "replaces entity tiles" is now verified by the absence of any baked
        // per-entity count endpoint.
        assertFalse(dashboard.contains("apiPath: '/"), "no entity count tile should be baked when widgets are declared");
        assertTrue(dashboard.contains("loadKpis"), "the dashboard should carry the KPI loading machinery");
        assertTrue(dashboard.contains("loadWidgetValue"), "the KPI tiles should delegate to the reports store's widget fetch");
        // Custom widgets are baked into the page: the kpi fetches its endpoint, the page is iframed.
        assertTrue(dashboard.contains("\"url\":\"/services/js/orders/custom/health.js\""),
                "the custom kpi widget's endpoint should be baked into the dashboard");
        assertTrue(dashboard.contains("\"kind\":\"page\"") && dashboard.contains("\"url\":\"/services/web/orders/custom/funnel.html\""),
                "the custom page widget should be baked with its url");
        assertTrue(dashboard.contains("'" + PROJECT + ":orders-model.t.' + w.tId"),
                "the custom widget label should carry the model-catalog translation key");
        // The widgets' placement is baked with them: the tabs are made of it, and a widget without a
        // section is not shown at all.
        // The page is evaluated, not grepped: an apostrophe in an authored section once ended the string
        // literal it was written into, which is a syntax error that takes the whole dashboard down, and
        // an order of 0 once vanished as falsy.
        Map<String, Map<String, Object>> baked = evaluateDashboardWidgets(dashboard);
        assertEquals("Today's work", baked.get("SystemHealth")
                                          .get("section"));
        assertEquals(0, ((Number) baked.get("SystemHealth")
                                       .get("order")).intValue(),
                "an order of 0 is an order");
        assertEquals("Sales", baked.get("SalesFunnel")
                                   .get("section"));
        assertEquals(1, ((Number) baked.get("SalesFunnel")
                                       .get("order")).intValue());
        assertEquals("full", baked.get("SalesFunnel")
                                  .get("size"));
        assertEquals("System Health", baked.get("SystemHealth")
                                           .get("label"));
        assertTrue(monthly.contains("\"section\": \"Sales\""), "a report widget carries its section on the .report");
        // ... and its label lands in the model translation catalog.
        String modelCatalog = contentOf("i18n/en-US/orders.model.json");
        assertTrue(modelCatalog.contains("\"widgetSystemHealth\": \"System Health\""),
                "the custom widget's label should land in the model catalog");
        // BPM process and user-task labels land in the catalog's processes section, keyed by BPMN id
        // (the authored process / step name). The task itself carries the key of its entry - the
        // .bpmn declares the catalog, the inbox serves it per task - so an Approve / Issue / Send
        // button follows the locale instead of always showing the English BPMN name, in a shell that
        // has no idea which module raised the task. Everything is known at generation time.
        assertTrue(modelCatalog.contains("\"processes\"") && modelCatalog.contains("\"managerReview\": \"Manager Review\""),
                "the BPM user-task labels should land in the en catalog's processes section, got: " + modelCatalog);
        assertTrue(modelCatalog.contains("\"OrderApproval\": \"Order Approval\""),
                "the process' own name should land there too - the Inbox renders '<process> - <task>', got: " + modelCatalog);

        // The report-file template also emits the report's label catalog (report + columns + the
        // widget's tile label) under the '<Name>-report' translation prefix.
        String reportPayload =
                "{\"template\":\"template-application-ui-harmonia-java/template/template-report-file.js\",\"parameters\":{}}";
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(reportPayload)
                                                 .when()
                                                 .post("/services/ide/generate/model/" + WORKSPACE + "/" + PROJECT
                                                         + "?path=OrdersByMonth.report")
                                                 .then()
                                                 .statusCode(201));

        // The shell lists the reports from the manifest the intent baked into its configuration
        // (#8277), not from a walk of the registry through the core repository API - which only
        // ADMINISTRATOR and OPERATOR may call. Run the SHIPPED reports store over the GENERATED
        // config.js: every report is listed in the intent's order, one the reader may not read (the
        // platform leaves it out of the project's readable reports) is left out, and the platform's
        // one answer is all that is requested - no report runs to decide it (#8699).
        String config = contentOf("gen/orders/js/config.js");
        String store = runReportsStore(config, "OrdersByCustomer");
        String[] listed = store.split("\n--\n", -1)[0].split("\n");
        String requested = store.split("\n--\n", -1)[1];
        assertEquals(List.of("OrdersByMonth", "BigOrderItems", "OrderBalance", "OrderItemCorrespondence", "OrderStatement"),
                java.util.Arrays.stream(listed)
                                .map(line -> line.substring(0, line.indexOf('|')))
                                .toList(),
                "every report but the forbidden OrdersByCustomer, in the intent's order: " + store);
        assertFalse(requested.contains("/services/core/repository/"), "the store asks the repository API nothing: " + requested);
        assertEquals("/services/platform/reports?project=" + PROJECT, requested,
                "the store asks the platform once which reports the reader may read, and runs none of them: " + requested);
        // The manifest's URLs are the paths the report-file template generated the page and controller
        // to - asserted on the files, for the report generated just above.
        String byMonth = java.util.Arrays.stream(listed)
                                         .filter(line -> line.startsWith("OrdersByMonth|"))
                                         .findFirst()
                                         .orElseThrow(() -> new AssertionError("OrdersByMonth is listed: " + store));
        String[] entry = byMonth.split("\\|");
        assertEquals("Revenue (this month)", entry[3], "the entry carries its widget: " + byMonth);
        String webPrefix = "/services/web/" + PROJECT + "/";
        String javaPrefix = "/services/java/" + PROJECT + "/";
        assertTrue(entry[1].startsWith(webPrefix) && resource(entry[1].substring(webPrefix.length())).exists(),
                "the manifest's page url names the generated page: " + entry[1]);
        assertTrue(entry[2].startsWith(javaPrefix) && resource(entry[2].substring(javaPrefix.length()) + ".java").exists(),
                "the manifest's apiBase names the generated controller: " + entry[2]);
        String catalog = contentOf("i18n/en-US/OrdersByMonth.report.json");
        assertTrue(catalog.contains("\"OrdersByMonth-report\""), "the catalog should be keyed by the report translation prefix");
        assertTrue(catalog.contains("\"widgetOrdersByMonth\": \"Revenue (this month)\""),
                "the KPI widget's tile label should land in the report catalog");
        assertTrue(catalog.contains("\"OrdersByMonth\": \"Orders By Month\""), "the report label should land in the catalog");
    }

    @Test
    void expansion_generates_the_span_handlers_and_the_status_badge_stack() {
        // A non-document master with an EntityStatus badge, a date-function calculated field and a
        // month expansion spreading the principal across generated installments.
        String loanYaml =
                """
                        name: loans
                        entities:
                          - name: LoanStatus
                            kind: setting
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: name, type: string, required: true, length: 100 }
                          - name: Loan
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: name, type: string, required: true, length: 100 }
                              - { name: startDate, type: date, required: true }
                              - { name: endDate, type: date, required: true }
                              - { name: principal, type: decimal, required: true }
                              - { name: months, type: decimal, scale: 0, readOnly: true, calculatedOnCreate: "monthsBetween(StartDate, EndDate)", calculatedOnUpdate: "monthsBetween(StartDate, EndDate)" }
                              - { name: periods, type: integer, readOnly: true }
                            relations:
                              - { name: Status, kind: manyToOne, to: LoanStatus, function: EntityStatus, init: 1 }
                          - name: LoanInstallment
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: dueDate, type: date }
                              - { name: amount, type: decimal }
                            relations:
                              - { name: Loan, kind: manyToOne, to: Loan, composition: true, required: true }
                        expansions:
                          - name: installments
                            from: Loan
                            into: LoanInstallment
                            unit: month
                            between: { start: startDate, end: endDate }
                            map: { dueDate: period }
                            spread: { total: principal, into: amount, round: 2 }
                            count: periods
                        """;
        writeIntent(loanYaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        // The glue carries the per-event expansion handlers with the pre-rendered Java pieces - the
        // reconciliation pair plus the cleanup that takes the generated rows down with their master.
        String glue = contentOf("loans.glue");
        assertTrue(glue.contains("\"expansions\""), "the .glue should carry the expansions collection");
        assertTrue(glue.contains("InstallmentsExpansionOnCreate"), "an OnCreate handler entry is expected");
        assertTrue(glue.contains("InstallmentsExpansionOnUpdate"), "an OnUpdate handler entry is expected");
        assertTrue(glue.contains("\"expansionCleanups\""), "the .glue should carry the expansionCleanups collection");
        assertTrue(glue.contains("InstallmentsExpansionOnDelete"), "an OnDelete cleanup entry is expected");

        // The EntityStatus relation lands as the DOCUMENT_STATUS widget on a NON-document entity.
        String model = contentOf("loans.model");
        assertTrue(model.contains("\"widgetType\": \"DOCUMENT_STATUS\""), "the EntityStatus FK should carry the status widget type");

        // Events template: the generated handler owns the child set, spreads with a last-row
        // remainder and writes the count back via a TARGETED single-column updateProperty (only the
        // count column is in the UPDATE statement, so the stale message copy of the master cannot
        // revert concurrent writes to other columns, and no event fires).
        generateFromModel("template-application-events-java/template/template.js", "loans.glue");
        String onCreate = codeOf("gen/events/loans/InstallmentsExpansionOnCreate.java");
        assertTrue(onCreate.contains("intent-test-Loan-Loan\""), "the OnCreate handler binds the master's create topic");
        assertTrue(onCreate.contains("d.plusMonths(1)"), "unit month steps by month");
        assertTrue(onCreate.contains("total.subtract(share.multiply("), "the last row absorbs the rounding remainder");

        // The child set is RECONCILED, not rebuilt (#6817): a handler has no transaction boundary, so
        // wiping every row before recreating the set meant a failure partway through committed the
        // deletes and only some of the inserts - rows destroyed for good. Only the rows that fell out
        // of the span may be deleted, the rows whose period survives are kept and re-spread in place.
        assertTrue(onCreate.contains("kept.putIfAbsent(row.DueDate, row)"), "a row whose period survives the span change must be kept");
        assertTrue(onCreate.contains("!wanted.contains(row.DueDate)"), "only a row outside the new span may be deleted");
        assertTrue(onCreate.contains("children.updateDerived(child.Id, reshare)"),
                "a kept row's share is re-spread in place, as a targeted write that still publishes -updated for the roll-ups");
        assertFalse(onCreate.matches("(?s).*for \\(LoanInstallmentEntity row : existing\\) \\{\\s*children\\.delete\\(row\\);.*"),
                "the unconditional wipe of the whole child set must be gone");
        assertTrue(onCreate.contains("new LoanRepository().updateProperty(master.Id, \"Periods\", Integer.valueOf(periods.size()))"),
                "the count write-back must be a targeted single-column updateProperty");
        assertFalse(onCreate.contains("updateWithoutEvent"),
                "the count write-back must not full-row merge (updateWithoutEvent) - that reverts concurrent writes to other columns");
        String onUpdate = codeOf("gen/events/loans/InstallmentsExpansionOnUpdate.java");
        assertTrue(onUpdate.contains("intent-test-Loan-Loan-updated\""), "the OnUpdate handler binds the -updated topic");

        // The master's delete removes the rows the expansion generated. Nothing else would: a foreign
        // key never becomes a database constraint, so the rows would otherwise outlive their master as
        // orphans and keep feeding the roll-ups and reports. They go through the child repository, so
        // each row's delete event still fires.
        String onDelete = contentOf("gen/events/loans/InstallmentsExpansionOnDelete.java");
        assertTrue(onDelete.contains("intent-test-Loan-Loan-deleted\""), "the OnDelete handler binds the -deleted topic");
        assertTrue(onDelete.contains("LoanInstallmentRepository children = new LoanInstallmentRepository()"),
                "the cleanup must delete through the child repository so the per-row delete events fire");
        assertTrue(onDelete.contains("Criteria.create().eq(\"Loan\", master.Id)"), "the cleanup must scope to the master's own rows");
        assertTrue(onDelete.contains("children.delete(row)"), "the cleanup must delete every generated row");
        assertFalse(onDelete.contains("updateProperty"), "the cleanup must not write back to the master - the master row is gone");
        assertFalse(onDelete.contains("${"), "the cleanup template must render every placeholder");

        // Harmonia UI: the status renders as the title-bar badge (not an editable input) and the
        // calculated field previews live via the calc evaluator with the date functions.
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "loans.model");
        String formView = contentOf("gen/loans/views/Loan/Loan-form.html");
        assertTrue(formView.contains("statusVariant(statusText(), form.Status)"),
                "the form should render the status badge, coloured by the status id first (#8373)");
        assertFalse(formView.contains("f_Status"), "the status must not render as an editable input");
        String formJs = contentOf("gen/loans/js/components/pages/Loan/LoanFormPage.js");
        assertTrue(formJs.contains("harmoniaCalcEval"), "the form should carry the live calc evaluator");
        assertTrue(formJs.contains("monthsBetween"), "the evaluator should include the date functions");
        assertTrue(formJs.contains("recalcCalculated"), "the form should recompute calculated fields live");
    }

    @Test
    void month_and_week_fields_generate_the_harmonia_pickers() {
        // month (YYYY-MM) and week (YYYY-Www) are stored as VARCHAR strings; the widget is chosen from
        // the logical type, and the Harmonia form renders the dedicated pickers rather than plain inputs.
        String yaml = """
                name: planning
                entities:
                  - name: Plan
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                      - { name: period, type: month }
                      - { name: sprint, type: week }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        // The model carries the picker widget types (both columns are VARCHAR under the hood).
        String model = contentOf("planning.model");
        assertTrue(model.contains("\"widgetType\": \"MONTH\""), "the month field must carry the MONTH widget type");
        assertTrue(model.contains("\"widgetType\": \"WEEK\""), "the week field must carry the WEEK widget type");

        // The Harmonia form renders the real pickers, not plain <input type="month|week">.
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "planning.model");
        String formView = contentOf("gen/planning/views/Plan/Plan-form.html");
        assertTrue(formView.contains("x-h-month-picker"), "the month field must render the Harmonia month picker");
        assertTrue(formView.contains("x-h-week-picker"), "the week field must render the Harmonia week picker");
        assertFalse(formView.contains("type=\"month\""), "the plain native month input must be gone");
        assertFalse(formView.contains("type=\"week\""), "the plain native week input must be gone");
    }

    @Test
    void postings_generates_the_idempotent_resumable_handler() {
        writeIntent(POSTING_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        // The glue carries the posting handler entry with the pre-rendered pieces.
        String glue = contentOf("postingtest.glue");
        assertTrue(glue.contains("\"postings\""), "the .glue should carry the postings collection");
        assertTrue(glue.contains("OrderLedger"), "the posting className should be carried in the glue");

        // Events template: the generated handler is idempotent + resumable + amendable. It derives the
        // full content first and compares it with the existing post: identical is a no-op, different is
        // either a half-post to complete or an amended source to rewrite from (#7071). The writes that
        // rewrite are ONE transaction (#7132) - across STEPS the model stays non-transactional, a bad
        // post being unwound by a correcting entry.
        generateFromModel("template-application-events-java/template/template.js", "postingtest.glue");
        String posting = codeOf("gen/events/postingtest/OrderLedgerPosting.java");
        assertTrue(posting.contains("implements MessageHandler"), "the posting is a self-describing message handler");
        assertTrue(posting.contains("-transitioned"), "it listens on the source's -transitioned channel");
        assertTrue(posting.contains("derivedItems"), "it derives the full item set up front, to write AND to compare");
        assertTrue(posting.contains("existingTargets"), "it looks up an existing post by the back-reference (idempotency)");
        assertTrue(posting.contains("if (unchanged) {"), "a post that already says what the source derives now is a no-op");
        assertTrue(posting.contains("same(stored.Debit, derived.Debit)"), "every assigned item cell takes part in the comparison");
        assertTrue(posting.contains("itemsRepository.delete(stale)"), "a stale or partial item set is cleared before the rewrite");
        assertTrue(posting.contains("targetRepository.update(target) : targetRepository.save(target)"),
                "an existing post is rewritten in place, a fresh one created");
        // #7132: and all of it in one transaction - asserted by POSITION, since a header written outside
        // the block with the lines inside it would still "mention UnitOfWork".
        int unitOfWork = posting.indexOf("UnitOfWork.run(() -> {");
        assertTrue(unitOfWork > 0, "the write phase runs in a unit of work");
        assertTrue(posting.indexOf("itemsRepository.delete(stale)") > unitOfWork,
                "the stale rows are deleted inside the unit of work, not before it");
        assertTrue(posting.indexOf("targetRepository.update(target)") > unitOfWork, "the header is written inside the unit of work");
        assertTrue(posting.indexOf("itemsRepository.save(item)") > unitOfWork, "the derived lines are written inside the unit of work");
        // The Ledger carries no status lifecycle, so there is nothing to act on and nothing to guard.
        assertFalse(posting.contains("was NOT rewritten"), "a target with no status lifecycle is always rewritable");
    }

    @Test
    void posts_writes_every_row_of_one_source_event_in_one_transaction() {
        // #7179: the FLAT per-item mode (posts:, no header document) had the same multi-write shape as
        // the posting rewrite and no unit of work - one save per row, one transaction each. A row the
        // repository refused left the rows before it durable, and the guard here is coarser than the
        // posting's: it asks whether ANY row back-references this source, so the partial set read as a
        // finished post and no redelivery ever wrote the rest. The half-post was PERMANENT. The rows
        // are derived first and written together, so the guard sees a whole post or nothing.
        String yaml = """
                name: poststest
                entities:
                  - name: GoodsIssueStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                  - name: GoodsIssue
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, length: 40 }
                    relations:
                      - { name: Status, kind: manyToOne, to: GoodsIssueStatus, function: EntityStatus, init: 1 }
                  - name: GoodsIssueItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal, precision: 18, scale: 3 }
                    relations:
                      - { name: GoodsIssue, kind: manyToOne, to: GoodsIssue, composition: true, required: true }
                      - { name: Product, kind: manyToOne, to: Product }
                  - name: StockMovement
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal, precision: 18, scale: 3 }
                      - { name: factor, type: decimal, precision: 18, scale: 2 }
                      - { name: sequence, type: long }
                      - { name: direction, type: integer }
                      - { name: ledger, type: string, length: 20 }
                    relations:
                      - { name: Product, kind: manyToOne, to: Product }
                      - { name: GoodsIssue, kind: manyToOne, to: GoodsIssue }
                  - name: StockNote
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string, length: 100 }
                    relations:
                      - { name: GoodsIssue, kind: manyToOne, to: GoodsIssue }
                posts:
                  - name: goodsIssueLedger
                    forEntity: GoodsIssue
                    event: 2
                    forEach: items
                    into: StockMovement
                    idempotentBy: GoodsIssue
                    set:
                      Product: item.Product
                      Quantity: "-item.Quantity"
                      Factor: -1.5
                      Sequence: 7
                      Direction: 2
                      Ledger: issued
                  - name: goodsIssueNote
                    forEntity: GoodsIssue
                    event: create
                    into: StockNote
                    idempotentBy: GoodsIssue
                    set:
                      Note: source.Number
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        String glue = contentOf("poststest.glue");
        assertTrue(glue.contains("\"posts\""), "the .glue should carry the posts collection");
        assertTrue(glue.contains("GoodsIssueLedger"), "the post className should be carried in the glue");

        generateFromModel("template-application-events-java/template/template.js", "poststest.glue");
        String post = codeOf("gen/events/poststest/GoodsIssueLedgerPost.java");
        assertTrue(post.contains("implements MessageHandler"), "the post is a self-describing message handler");
        assertTrue(post.contains("-transitioned"), "a status-triggered post listens on the source's -transitioned channel");
        assertTrue(post.contains("Criteria.create().eq(\"GoodsIssue\", source.Id)"), "the guard asks the back-reference on the target");
        // Asserted by POSITION, since a save left inside the derivation loop would still "mention
        // UnitOfWork": every row is mapped in memory first, and the ONE save site sits inside the block.
        int derived = post.indexOf("rows.add(row)");
        int unitOfWork = post.indexOf("UnitOfWork.run(() -> {");
        int save = post.indexOf("targetRepository.save(row)");
        assertTrue(derived > 0, "the rows must be derived into a list before anything is written");
        assertTrue(unitOfWork > derived, "the unit of work must open after the derivation, not around the reads");
        assertTrue(save > unitOfWork, "every row must be saved inside the unit of work");
        assertEquals(save, post.lastIndexOf("targetRepository.save(row)"),
                "there must be exactly ONE save site - a second one outside the block would write rows unprotected");
        assertFalse(post.contains("${"), "the post template must render every placeholder");
        // #7287: a constant is rendered for the TARGET COLUMN's Java type. A decimal column is a
        // BigDecimal and a long one a Long in the generated entity, so the bare `-1.5` / `7` this used
        // to emit did not compile - and neither did a bare identifier for the text.
        assertTrue(post.contains("row.Factor = new java.math.BigDecimal(\"-1.5\");"),
                "a decimal column takes a BigDecimal, not a bare double literal: " + post);
        assertTrue(post.contains("row.Sequence = 7L;"), "a long column takes a long literal, not a bare int: " + post);
        assertTrue(post.contains("row.Direction = 2;"), "an integer column keeps the bare integer: " + post);
        assertTrue(post.contains("row.Ledger = \"issued\";"), "a text column takes an escaped string literal: " + post);

        // The single-row mode (no forEach) writes one row through one repository call - a transaction on
        // its own, so it needs no unit of work and must not pretend to open one.
        String single = codeOf("gen/events/poststest/GoodsIssueNotePost.java");
        assertTrue(single.contains("targetRepository.save(row)"), "the single-row post writes its one row");
        assertFalse(single.contains("UnitOfWork"), "one repository call is already one transaction");
    }

    @Test
    void a_post_is_not_rewritten_once_the_created_document_has_left_the_status_it_was_created_in() {
        // #7071: an amended source (rejected, edited, re-issued) raises the SAME moment again, and the
        // post it already carries must follow it - but only while nobody has acted on the created
        // document. Once the entry has moved off the status the posting created it in, someone owns it:
        // rewriting it behind their back is worse than the divergence, so the handler reports it and
        // leaves the correction to a reversing entry.
        writeIntent(POSTING_YAML.replace("""
                      - { name: Order, kind: manyToOne, to: Order }
                """, """
                      - { name: Order, kind: manyToOne, to: Order }
                      - { name: Status, kind: manyToOne, to: LedgerStatus, function: EntityStatus, init: 1 }
                  - name: LedgerStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                """));
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        generateFromModel("template-application-events-java/template/template.js", "postingtest.glue");
        String posting = codeOf("gen/events/postingtest/OrderLedgerPosting.java");
        assertTrue(posting.contains("if (!(target.Status != null && target.Status == 1)) {"),
                "the rewrite must be gated on the created document still holding the status it was created in");
        assertTrue(posting.contains("was NOT rewritten"), "a refused rewrite must be reported, never silent");
    }

    @Test
    void conditional_rule_column_emits_a_classifier_ternary_and_a_runtime_guard() {
        // #6534: the account column is chosen by a source classifier - rule(by: Method, cases: {...}) -
        // so ONE item row replaces the when:-gated row pair. The generated handler reads the rule row's
        // column selected at runtime and null-guards the whole selection (an undetermined account skips
        // the posting fail-soft), instead of statically null-checking every case column.
        String yaml =
                """
                        name: condposting
                        entities:
                          - name: Account
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: number, type: string }
                          - name: PaymentMethodType
                            kind: setting
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: name, type: string, required: true, length: 100 }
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
                          - name: Ledger
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: memo, type: string, length: 400 }
                            relations:
                              - { name: Payment, kind: manyToOne, to: Payment }
                          - name: LedgerLine
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: debit, type: decimal, precision: 18, scale: 2 }
                            relations:
                              - { name: Ledger, kind: manyToOne, to: Ledger, composition: true, required: true }
                              - { name: Account, kind: manyToOne, to: Account, required: true }
                        postings:
                          - name: paymentLedger
                            event: { onCreate: Payment }
                            creates: Ledger
                            backReference: Payment
                            rule: { entity: PostingRule, match: { documentType: "Payment" } }
                            items:
                              - { Account: "rule(by: Method, cases: { 1: BankAccount, 2: CashAccount }, default: SuspenseAccount)", debit: "Amount" }
                        """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "condposting.glue");
        String posting = codeOf("gen/events/condposting/PaymentLedgerPosting.java");
        assertTrue(
                posting.contains("Calc.eval(\"Method\", source, 6).compareTo(new java.math.BigDecimal(\"1\")) == 0 ? ruleRow.BankAccount"),
                "the account is a classifier ternary over the rule row's columns");
        assertTrue(posting.contains("ruleRow.CashAccount") && posting.contains("ruleRow.SuspenseAccount"),
                "every case column + the default is reachable from the ternary");
        // The guard is over the dynamic SELECTION - the classifier ternary itself - which together with
        // the assertFalse below is what distinguishes it from a static per-column skip. Matched on the
        // guard rather than the explanatory comment that trails it.
        assertTrue(posting.contains("if ((Calc.eval(\"Method\", source, 6)"),
                "the whole selection is null-guarded at runtime (fail-soft skip)");
        assertFalse(posting.contains("if (ruleRow.BankAccount == null)"),
                "a conditional case column must NOT be a static usedRuleColumns skip");
    }

    @Test
    void generates_with_items_copies_the_lines_and_the_target_document_resums_its_header() {
        // A create-from with an `items:` block clones the source's lines into the target and saves each
        // through the target item repository, so the target document's own line logic fires: every line
        // save synchronously re-sums the master (reload the header, sum the lines, persist the totals
        // through the targeted mutation). The header total therefore equals the sum of its lines - which
        // it did NOT while that recompute ran inside the create-from's unit of work and read its own
        // just-created header back as null, committing the zeros the header was inserted with (issue
        // #7096). The runtime end-to-end assertion (published app, POSTs, header total == sum) is
        // IntentGeneratesItemsIT; this pins the emitted mechanism it depends on.
        String genYaml = """
                name: billing
                entities:
                  - name: Proforma
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: net,    type: decimal, precision: 18, scale: 2, aggregate: true }
                  - name: ProformaItem
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal, precision: 18, scale: 2, required: true }
                      - { name: price,    type: decimal, precision: 18, scale: 2, required: true }
                      - { name: net,      type: decimal, precision: 18, scale: 2, calculatedOnCreate: "round(Quantity * Price, 2)" }
                    relations:
                      - { name: Proforma, kind: manyToOne, to: Proforma, composition: true, required: true }
                  - name: Invoice
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: net,    type: decimal, precision: 18, scale: 2, aggregate: true }
                  - name: InvoiceItem
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal, precision: 18, scale: 2, required: true }
                      - { name: price,    type: decimal, precision: 18, scale: 2, required: true }
                      - { name: net,      type: decimal, precision: 18, scale: 2, calculatedOnCreate: "round(Quantity * Price, 2)" }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                generates:
                  - name: invoice-from-proforma
                    from: Proforma
                    to: Invoice
                    forEntity: Proforma
                    map:
                      number: number
                    items:
                      from: ProformaItem
                      to: InvoiceItem
                      map:
                        quantity: quantity
                        price: price
                """;
        writeIntent(genYaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        // The create-from clones each source line and saves it through the target's item repository...
        generateFromModel("template-application-events-java/template/template.js", "billing.glue");
        String generate = codeOf("gen/events/billing/InvoiceFromProformaGenerate.java");
        assertTrue(generate.contains("ProformaItemRepository()"), "the create-from must read the source lines from their repository");
        assertTrue(generate.contains("InvoiceItemRepository().save(item)"),
                "each cloned line must be saved through the target item repository so its line logic fires");

        // ...and the target item repository re-sums the master on every line save, through the master's
        // recalculate: reload the header by id and persist ONLY the total columns via the targeted
        // mutation (super.updateProperties) - the write-then-query-then-targeted-update pattern #7096 is
        // about.
        generateFromModel("template-application-dao-java/template/template.js", "billing.model");
        String itemRepository = codeOf("gen/billing/data/invoice/InvoiceItemRepository.java");
        assertTrue(itemRepository.contains("new InvoiceRepository().recalculate(saved.Invoice)"),
                "a line save must re-sum its master document synchronously");
        String masterRepository = codeOf("gen/billing/data/invoice/InvoiceRepository.java");
        assertTrue(masterRepository.contains("public InvoiceEntity recalculate(Object id)"),
                "the master must expose the by-id recalculate the line save calls");
        assertTrue(masterRepository.contains("findById(id)") && masterRepository.contains("super.updateProperties(id, totals)"),
                "recalculate must reload the header by id and persist the totals through the targeted mutation");
    }

    @Test
    void generates_completion_hook_flips_the_source_via_targeted_update() {
        // A create-from with a sourceStatus completion hook: after the Invoice is created, the Proforma
        // flips to status 3 - via a TARGETED single-column write (updateProperty), never a full-row
        // merge of the stale pre-generation snapshot (which would clobber concurrent writes to the source).
        String genYaml = """
                name: proforma
                entities:
                  - name: ProformaStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                  - name: Proforma
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: ProformaStatus, function: EntityStatus, init: 1 }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                generates:
                  - name: invoice-from-proforma
                    from: Proforma
                    to: Invoice
                    forEntity: Proforma
                    sourceStatus: 3
                """;
        writeIntent(genYaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        generateFromModel("template-application-events-java/template/template.js", "proforma.glue");
        String generate = codeOf("gen/events/proforma/InvoiceFromProformaGenerate.java");
        // The completion hook flips the source status via the targeted primitive - and the
        // "-transitioned" announcement RIDES that very write (#7160), so the flip and its event are
        // recorded in the outbox by one statement pair inside the unit's own transaction.
        // (the create-from's body is a create(Integer sourceId) method both the button endpoint and an
        // event trigger call - hence sourceId rather than the posted request's id, since #6711.)
        assertTrue(generate.contains("updateAuthored(sourceId, java.util.Map.of(\"Status\", 3),"),
                "the source status must be flipped with the targeted updateAuthored write");
        // Anchored on the topic ARGUMENT, not the bare word: the explanatory comments around the flip
        // name "-transitioned" too, and a comment must not stand in for the announcement.
        assertTrue(generate.contains(TRANSITIONED_PUBLISH), "it should announce the source's -transitioned channel");
        // The event must not be published on the side, past the write's own transaction: a crash
        // between the commit and a separate send loses it outright, and EventOutboxRelayJob cannot
        // recover what was never recorded.
        assertFalse(generate.contains("Producer.sendToTopicDurable"),
                "the -transitioned announcement must ride the write into the outbox, not a bare publish");
        // ...NOT the full-row merge that would revert a concurrent write to the source row (the actual
        // call pattern; an explanatory code comment naming it is expected and must not trip this).
        assertFalse(generate.contains("Repository().updateWithoutEvent(source)"),
                "the source flip must NOT go through a full-row updateWithoutEvent (stale-snapshot clobber)");
        // The flip runs BEFORE the target is saved. It is a lifecycle move the source's repository
        // enforces, so a move the graph does not declare must throw with nothing yet created - flipping
        // afterwards left a committed document behind whose source never transitioned, and the guard on
        // the back-reference then made a redelivery return that document instead of repairing the flip.
        int flip = generate.indexOf("updateAuthored(sourceId, java.util.Map.of(\"Status\", 3),");
        int save = generate.indexOf("Repository().save(target)");
        assertTrue(flip < save, "the source flip must precede the target save, got flip@" + flip + " save@" + save);

        // #7069: the header, its lines and the flip are ONE transaction, so a line the target refuses
        // takes the header and the flip with it. Written as separate transactions, a create-from that
        // failed on a line left a header-only document behind whose source was already marked as
        // generated-from - and answered 500 while doing it.
        // A unit the database rolled back to break a deadlock is run once more (#8341).
        assertTrue(generate.contains("UnitOfWork.callRetryingDeadlock(() -> {"), "the create-from body must run as one unit of work");
        int unit = generate.indexOf("UnitOfWork.callRetryingDeadlock(() -> {");
        assertTrue(unit < flip && unit < save, "the unit of work must open before the flip and the save");
        // ...and the announcement is recorded INSIDE it (#7160), which is what makes it atomic with the
        // flip. It still states a COMPLETED transition: a unit's events reach the broker only once the
        // whole unit has committed, so a target its lines refuse takes the flip and its notice along.
        int announcement = generate.indexOf(TRANSITIONED_PUBLISH);
        assertTrue(unit < announcement && announcement < generate.indexOf("\n        });"),
                "the -transitioned announcement must be recorded inside the unit of work, got announcement@" + announcement);

        // The completion hook also IMPLIES the from-status guard (#7068): a Proforma already standing
        // at the status the hook writes has been invoiced, so a second click - or a second POST to the
        // endpoint - is refused with 409 instead of minting a second invoice for the same customer.
        assertTrue(generate.contains("Calc.eval(\"Status\", source, 0).intValue()"),
                "the run endpoint must read the source's status before creating anything");
        assertTrue(generate.contains("if (!(currentStatus != 3))"), "the implied guard is the completion hook's own status");
        assertTrue(generate.contains("Response.setStatus(409)"), "a barred status must be refused with 409");
        // BEFORE the create: a guard that runs after the document exists is not a guard. And under the
        // source's row lock, in the create's own unit (#7827): concurrent clicks take turns instead of
        // all reading the unflipped status.
        int sourceLock = generate.indexOf("sourceRepository.lockForUpdate(req.id)");
        int guard = generate.indexOf("throw new WrongStatus(currentStatus)");
        assertTrue(sourceLock >= 0 && sourceLock < guard, "the status guard must read the source under its row lock");
        assertTrue(guard < generate.indexOf("return create(req.id"), "the status guard must be asked before the create-from runs");

        // The custom-action BUTTON localizes like every other label: the descriptor carries the
        // model-catalog translation key (the renderer shows T(translation.key, label)), and the
        // label lands in the generated en catalog's actions section - hardcoded-English Void /
        // Save-as-Template buttons on an otherwise translated app were the reported defect.
        String descriptor = contentOf("invoice-from-proforma-generate-action.json");
        // ...and carries the same guard, so the button stops offering itself on an invoiced Proforma
        // instead of leading the user into the 409 (#7068).
        assertTrue(
                descriptor.contains("\"guard\"") && descriptor.contains("\"property\": \"Status\"") && descriptor.contains("\"blocked\""),
                "the action descriptor must carry the from-status guard, got: " + descriptor);
        assertTrue(descriptor.contains("\"translation\"") && descriptor.contains(PROJECT + ":proforma-model.actions.invoice-from-proforma"),
                "the action descriptor must carry the model-catalog translation key, got: " + descriptor);
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "proforma.model");
        String actionCatalog = contentOf("i18n/en-US/proforma.model.json");
        assertTrue(actionCatalog.contains("\"actions\"") && actionCatalog.contains("\"invoice-from-proforma\""),
                "the action label must land in the en catalog's actions section, got: " + actionCatalog);
    }

    @Test
    void generates_reopen_returns_the_source_when_its_target_is_retired() {
        // The other half of the completion hook (#6868). `sourceStatus:` moves the Proforma OFF the
        // status its own trigger qualifies on, deliberately - so the guard-claimed source stops matching.
        // The at-most-once guard learned to step over a RETIRED target (#6814), which frees the
        // Proforma's one-shot slot, but nothing could refill it: the Proforma stands at INVOICED and its
        // lifecycle offers no way back to APPROVED, so no qualifying -transitioned was ever published
        // again and this event-only create-from had no reissue path at all. `sourceStatusOnRetire:`
        // declares the move back, and the reissue is then the ORDINARY path.
        String genYaml = """
                name: reissue
                entities:
                  - name: ProformaStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                  - name: Proforma
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: ProformaStatus, function: EntityStatus, init: 1 }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                    relations:
                      - { name: Proforma, kind: manyToOne, to: Proforma }
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                generates:
                  - name: invoice-from-proforma
                    from: Proforma
                    to: Invoice
                    forEntity: Proforma
                    event: { onTransition: Proforma, when: "Status == APPROVED" }
                    map: { Proforma: id }
                    sourceStatus: INVOICED
                    sourceStatusOnRetire: APPROVED
                seeds:
                  - name: proforma-statuses
                    entity: ProformaStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: APPROVED }
                      - { id: 3, name: INVOICED }
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT,     stage: draft }
                      - { id: 2, name: ISSUED,    stage: live }
                      - { id: 3, name: CANCELLED, stage: cancelled }
                      - { id: 4, name: VOIDED,    stage: void }
                """;
        writeIntent(genYaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        generateFromModel("template-application-events-java/template/template.js", "reissue.glue");
        String reopen = codeOf("gen/events/reissue/InvoiceFromProformaGenerateReopen.java");
        // It listens on the TARGET's -transitioned topic - the channel every routed status write
        // publishes, so a void performed by a transitions button, a workflow setter or another
        // completion hook is seen the same way.
        assertTrue(reopen.contains("implements MessageHandler"), "the reopen must be a self-describing message handler");
        assertTrue(reopen.contains("return \"" + PROJECT + "-Invoice-Invoice-transitioned\""),
                "the reopen must bind the TARGET's -transitioned topic, got: " + reopen);
        // What counts as retired is the seeds' `stage:` classification and nothing else - both retiring
        // stages, in seed order, and NOT the draft/live ones. Same resolution as the guard's own, which
        // is why the two cannot disagree.
        assertTrue(reopen.contains("!(target.Status == 3 || target.Status == 4)"),
                "only a cancelled/void target may reopen the source, got: " + reopen);
        // It finds the source through the very back-reference the guard reads.
        assertTrue(reopen.contains("findById(target.Proforma)"), "the reopen must reach the source through the back-reference");
        // ...and acts only while the source still stands where THIS create-from's hook left it: that is
        // what makes it idempotent under redelivery, with no marker column to keep in step.
        assertTrue(reopen.contains("source.Status != 3"),
                "the reopen must act only while the source stands at the completion status, got: " + reopen);
        // ...and only while the slot is genuinely free - the create-from's own guard asked from this end,
        // over the SAME retiring classification. Delivery is at-least-once, so a REDELIVERED retirement
        // arrives after the replacement already exists; without this the source would be re-opened with a
        // live Invoice standing against it.
        assertTrue(
                reopen.contains("InvoiceEntity candidate :") && reopen.contains(".eq(\"Proforma\", target.Proforma)")
                        && reopen.contains("!(candidate.Status == 3 || candidate.Status == 4)"),
                "the reopen must refuse while any target of the source still counts, got: " + reopen);
        // ONE targeted status write, with the source's "-transitioned" notice riding it into the outbox -
        // flip and announcement commit together, so the create-from's own listener cannot miss the moment
        // that frees it. Anchored on the call, since the comments name the topic too.
        assertTrue(reopen.contains("java.util.Map.of(\"Status\", 2),"), "the reopen must write only the status column, got: " + reopen);
        assertTrue(reopen.contains("\"" + PROJECT + "-Proforma-Proforma-transitioned\");"),
                "the write must carry the SOURCE's -transitioned topic, or the trigger can never re-fire");
        assertFalse(reopen.contains("Producer.sendToTopic"),
                "the reopen must not publish beside its write - a broker outage would lose the announcement");

        // The event-driven create-from itself is unchanged: it still delegates to the same create(), and
        // its guard still steps over the retired document - which is what mints the replacement once the
        // reopen has re-published the source's transition.
        String onEvent = codeOf("gen/events/reissue/InvoiceFromProformaGenerateOnEvent.java");
        assertTrue(onEvent.contains("!(source.Status != null && source.Status == 2)"),
                "the trigger still qualifies on the status the source is returned to");
        String generate = codeOf("gen/events/reissue/InvoiceFromProformaGenerate.java");
        assertTrue(generate.contains("if (candidate.Status == null || !(candidate.Status == 3 || candidate.Status == 4)) {"),
                "the at-most-once guard must step over the retired target the reopen reacts to");
    }

    @Test
    void generates_when_list_guards_the_listener_by_status_and_trace_field() {
        // Issue #6957: a status two paths converge on (a resolves: lookup routes to it, an officer's
        // task sets it manually) is indistinguishable to a bare status guard - the SUCCESS log fires on
        // both. A `when` LIST is the AND of the status comparison and the lookup's own readOnly
        // `outcome:` trace field, so the rule fires only on the path that stamped it.
        String yaml = """
                name: fineflow
                entities:
                  - name: FineStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                  - name: Fine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string }
                      - { name: resolution, type: string, readOnly: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: FineStatus, function: EntityStatus, init: 1 }
                  - name: FineLog
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string }
                    relations:
                      - { name: Fine, kind: manyToOne, to: Fine }
                generates:
                  - name: log-identified
                    from: Fine
                    to: FineLog
                    forEntity: Fine
                    event:
                      onTransition: Fine
                      mode: append
                      when:
                        - "Status == IDENTIFIED"
                        - "resolution == found"
                    map: { Fine: id }
                seeds:
                  - name: fine-statuses
                    entity: FineStatus
                    rows:
                      - { id: 1, name: NEW }
                      - { id: 2, name: IDENTIFIED }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        generateFromModel("template-application-events-java/template/template.js", "fineflow.glue");
        String onEvent = codeOf("gen/events/fineflow/LogIdentifiedGenerateOnEvent.java");
        assertTrue(
                onEvent.contains(
                        "!(source.Status != null && source.Status == 2 && java.util.Objects.equals(source.Resolution, \"found\"))"),
                "every term of the when list must guard the re-loaded source, got: " + onEvent);
        assertTrue(onEvent.contains("-Fine-transitioned"), "the list form must not change the topic the listener binds");
    }

    @Test
    void field_label_and_its_country_variant_reach_the_catalog_and_the_application_configuration() {
        // Issue #6424: humanizing a name cannot produce an acronym, and a term that follows the
        // COMPANY's country cannot ride the language catalogs - they are per language and are not even
        // loaded in the default one. So the label seeds the catalog like any other, while the country
        // variants are generated into the app's configuration as their own overlay.
        String yaml = """
                name: payroll
                entities:
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - name: nationalId
                        type: string
                        label: National ID
                        countryLabels:
                          BG: ЕГН
                      - { name: name, type: string }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "payroll.model");

        String catalog = contentOf("i18n/en-US/payroll.model.json");
        assertTrue(catalog.contains("\"EMPLOYEE_NATIONAL_ID\": \"National ID\""),
                "the authored label must seed the property's catalog entry, so it is translated like any other: " + catalog);
        assertFalse(catalog.contains("National Id"), "and the humanized name must not be what the catalog carries");

        String config = contentOf("gen/payroll/js/config.js");
        assertTrue(config.contains("countryLabels: {\"BG\":{\"" + PROJECT + ":payroll-model.t.EMPLOYEE_NATIONAL_ID\":\"ЕГН\"}}"),
                "the overlay must be keyed by the very translation key the views bind, so the runtime needs one exact lookup: " + config);
    }

    @Test
    void a_required_value_is_refused_by_name_instead_of_by_the_database() {
        // #7069: a write that leaves a NOT NULL column empty used to reach the database and come back as
        // a driver-specific constraint violation - HTTP 500 carrying the physical column name, from which
        // the caller cannot tell what to fix. It is the same set the schema declares NOT NULL, so nothing
        // that used to be written is now refused; only the answer changed, to a 400 naming the property.
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "orders.model");

        String repository = codeOf("gen/orders/data/customer/CustomerRepository.java");
        assertTrue(repository.contains("FieldRefusals.required(\"" + PROJECT + ":orders-model\", \"Name\","),
                "the required field must be refused by name, from the catalog (#8775): " + repository);
        assertFalse(repository.contains("FieldRefusals.required(\"" + PROJECT + ":orders-model\", \"CreditLimit\","),
                "an optional field must not be refused");
        // A column carrying a DEFAULT is deliberately NOT in the set - the database supplies its value,
        // so an empty one is not missing, which is exactly what an intent relation's `init:` opening
        // status is. `IntentEmissionCoverageIT` covers that at runtime: creating a document without its
        // defaulted status still answers 200 and echoes the DB-applied default.
        // It gates the write: everything the repository computes itself (a document number, a uuid, a
        // calculated field) is assigned above it, and the insert happens below it.
        assertTrue(repository.indexOf("FieldRefusals.required(") < repository.indexOf("super.save(entity,"),
                "the required check must precede the insert");
    }

    @Test
    void an_authored_default_is_applied_before_the_create_time_calculations() {
        // #7104: `defaultValue:` was the column's DB DEFAULT and nothing else on the server, so the
        // database supplied it at INSERT - after the create-time calculations had already run in Java
        // and read a null. A purchase-order line posted without VatRate stored VatRate 20 from the
        // default and Vat 0 from the calculation that reads it, and only a later no-op update (whose
        // recalculation sees the stored default) put the two in agreement. The generated form hid it,
        // because the item dialog seeds the same default and posts it explicitly - so it was every REST
        // caller, import and server-side create that silently got a wrong total.
        writeIntent(
                """
                        name: purchasing
                        entities:
                          - name: OrderItem
                            fields:
                              - { name: id,       type: integer, primaryKey: true, generated: true }
                              - { name: quantity, type: decimal, precision: 18, scale: 3 }
                              - { name: price,    type: decimal, precision: 18, scale: 2 }
                              - { name: vatRate,  type: decimal, precision: 5,  scale: 2, defaultValue: 20 }
                              - { name: net,      type: decimal, precision: 18, scale: 2, calculatedOnCreate: "Quantity * Price", calculatedOnUpdate: "Quantity * Price" }
                              - { name: vat,      type: decimal, precision: 18, scale: 2, calculatedOnCreate: "Net * VatRate / 100", calculatedOnUpdate: "Net * VatRate / 100" }
                              - { name: billable, type: boolean, defaultValue: true }
                              - { name: stage,    type: string,  length: 20, defaultValue: DRAFT }
                              - { name: size,     type: string,  length: 20, defaultValue: '6" \\ wide' }
                        """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-dao-java/template/template.js", "purchasing.model");
        String repository = codeOf("gen/purchasing/data/orderitem/OrderItemRepository.java");

        // Each authored default is assigned on create, only when the write left the column empty, in a
        // literal of the property's own type.
        assertTrue(repository.contains(
                "if (entity.VatRate == null) {\n" + "            entity.VatRate = new java.math.BigDecimal(\"20\");\n" + "        }"),
                "the decimal default must be assigned when the write left the column empty: " + repository);
        assertTrue(repository.contains("entity.Billable = Boolean.TRUE;"), "a boolean default must be a boolean literal");
        assertTrue(repository.contains("entity.Stage = \"DRAFT\";"), "a string default must be a quoted string literal");
        // #7154: the literal used to be interpolated unescaped, so an authored inch mark ended it and
        // failed javac on the whole generated module - the exact blast radius the numeric branch parses
        // its text to avoid. A malformed default can at worst mis-value this one field.
        assertTrue(repository.contains("entity.Size = \"6\\\" \\\\ wide\";"),
                "a string default carrying a quote or a backslash must be escaped into the literal: " + repository);

        // ...and BEFORE the calculation that reads it, which is the whole point.
        assertTrue(
                repository.indexOf("entity.VatRate = new java.math.BigDecimal(\"20\")") < repository.indexOf(
                        "Calc.eval(\"Net * VatRate / 100\""),
                "the default must be applied before the create-time calculation that reads it: " + repository);

        // An existing row is never re-defaulted: the defaults belong to the create path alone, so a value
        // the user deliberately cleared stays cleared through update(). The create path is save() and
        // the checks' candidate row (#7544), which applies them too since an expression may read them.
        String vatRateDefault = "entity.VatRate = new java.math.BigDecimal(\"20\")";
        assertTrue(methodOf(repository, "public OrderItemEntity save(").contains(vatRateDefault),
                "save() must apply the default: " + repository);
        assertTrue(methodOf(repository, "public OrderItemEntity calculatedForCreate(").contains(vatRateDefault),
                "the checks' create-time candidate row must apply the default save() applies: " + repository);
        assertFalse(methodOf(repository, "public OrderItemEntity update(").contains(vatRateDefault),
                "the default must be applied on create only, never re-applied by update(): " + repository);
        assertFalse(methodOf(repository, "public OrderItemEntity calculatedForUpdate(").contains(vatRateDefault),
                "the checks' update-time candidate row must not re-apply the default either: " + repository);
    }

    @Test
    void an_authored_default_carrying_a_quote_keeps_the_schema_parseable() {
        // #7206: the .schema wrote the authored default into a JSON string verbatim, so an authored inch
        // mark ended that string and left the whole artefact unparseable - the synchronizer then created
        // NO table for any entity of the project, not just the one column's. The sibling of #7154 in the
        // other literal syntax the same value reaches.
        writeIntent("""
                name: sizing
                entities:
                  - name: Panel
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: size,  type: string, length: 20, defaultValue: '6" \\ wide' }
                      - { name: stage, type: string, length: 20, defaultValue: DRAFT }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-schema/template/template.js", "sizing.model");
        String schema = contentOf("gen/sizing/schema/" + PROJECT + ".schema");

        try {
            assertNotNull(new Gson().fromJson(schema, JsonObject.class));
        } catch (RuntimeException e) {
            throw new AssertionError("the emitted schema must be valid JSON: " + schema, e);
        }
        // And the DEFAULT the synchronizer reads back is the value as authored - escaping it keeps the
        // artefact parseable without changing what the column defaults to. A quote in it remains the
        // author's broken SQL, on that one column.
        Table table = schemasSynchronizer.parseSchema("/sizing-it/application.schema", schema)
                                         .getTables()
                                         .get(0);
        Map<String, String> defaults = new LinkedHashMap<>();
        for (TableColumn column : table.getColumns()) {
            defaults.put(column.getName(), column.getDefaultValue());
        }
        assertTrue(defaults.containsValue("6\" \\ wide"), "the authored default must reach the schema intact: " + defaults);
        assertTrue(defaults.containsValue("DRAFT"), "an ordinary default must be unchanged: " + defaults);
    }

    @Test
    void multilingual_entity_generates_the_translation_stack() {
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "orders.model");

        // Schema: the multilingual Country gets its sibling language table with the codbex shape.
        String schema = contentOf("gen/orders/schema/" + PROJECT + ".schema");
        assertTrue(schema.contains("ORDERS_COUNTRY_LANG"), "the schema should declare the <TABLE>_LANG table");
        assertTrue(schema.contains("\"name\": \"Language\""), "the language table should carry the Language column");
        assertTrue(schema.contains("\"name\": \"GUID\""), "the language table should carry the GUID primary key");
        assertFalse(schema.contains("ORDERS_CUSTOMER_LANG"), "a non-multilingual entity must not get a language table");
        // The language table's columns are named after the PROPERTY (the base table's are the physical
        // UPPER_SNAKE names), so `Name` and `Code2` here can only be language columns. The label gets
        // one; the arrival's business key, marked `translatable: false`, must not (#6545) - a
        // translated key is overlaid on every read and then matches the authored literal never again.
        assertTrue(schema.contains("\"name\": \"Name\""), "the translatable label should get a language column");
        assertFalse(schema.contains("\"name\": \"Code2\""),
                "a field marked translatable: false must get no language column at all: " + schema);

        // Java DAO: the entity says it is multilingual and which properties its language table carries,
        // and the reads translate in the query (#9165) - the repository no longer overlays after the read.
        String entity = codeOf("gen/orders/data/settings/CountryEntity.java");
        assertTrue(entity.contains("@org.eclipse.dirigible.sdk.db.Multilingual(table = \"ORDERS_COUNTRY_LANG\")"),
                "the multilingual entity should name its language table: " + entity);
        // the label only: the code2 key is marked translatable: false and gets no language column
        assertEquals(1, entity.split("@org.eclipse.dirigible.sdk.db.Translatable", -1).length - 1,
                "only the label should be translatable: " + entity);
        String repository = codeOf("gen/orders/data/settings/CountryRepository.java");
        for (String detour : List.of("Translator.translateList", "Translator.translateEntity", "Translator.idsWhere")) {
            assertFalse(repository.contains(detour), "the multilingual repository must not translate after the read: " + detour);
        }
        assertFalse(codeOf("gen/orders/api/settings/CountryController.java").contains("Translator."),
                "the multilingual controller must not search translations through the Translator");
        // The Settings report of untranslated records reads the language table, through the controller
        // (#8789).
        assertTrue(repository.contains("return Translator.coverage(\"ORDERS_COUNTRY\", \""),
                "the multilingual repository should count its untranslated rows");
        assertTrue(codeOf("gen/orders/api/settings/CountryController.java").contains("@Get(\"/translations\")"),
                "the multilingual controller should answer its translation coverage");
        String customerRepository = codeOf("gen/orders/data/customer/CustomerRepository.java");
        assertFalse(customerRepository.contains("Translator."), "a non-multilingual repository must stay untouched");
        assertFalse(codeOf("gen/orders/api/customer/CustomerController.java").contains("/translations"),
                "a non-multilingual controller has no translation coverage");

        // Shell config: the offered data languages feed the Region & Language setting, and the
        // multilingual entities the report of their untranslated records.
        String config = contentOf("gen/orders/js/config.js");
        assertTrue(config.contains("languages: [\"en\",\"bg\"]"), "config.js should carry the app's data languages");
        assertTrue(config.contains("translatableEntities: [{\"key\":\"" + PROJECT + ":orders-model.t.ORDERS_COUNTRY_plural\",\"label\":\"")
                && config.contains("\"url\":\"/services/java/" + PROJECT + "/gen/orders/api/settings/CountryController/translations\"}]"),
                "config.js should list the multilingual entity, and only it: " + config);
    }

    @Test
    void report_file_stack_generates_typed_column_filters() {
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        // Replay the Harmonia report-file template like the editor does. The generation service
        // derives the gen folder from the report file name (each report owns gen/<lowercased name>).
        String payload = "{\"template\":\"template-application-ui-harmonia-java/template/template-report-file.js\",\"parameters\":{}}";
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(payload)
                                                 .when()
                                                 .post("/services/ide/generate/model/" + WORKSPACE + "/" + PROJECT
                                                         + "?path=OrdersByCustomer.report")
                                                 .then()
                                                 .statusCode(201));

        // Backend: the report repository validates and applies per-column conditions over the wrapped
        // query, typed from the report's own column metadata.
        String repository = codeOf("gen/ordersbycustomer/data/reports/OrdersByCustomerRepository.java");
        assertTrue(repository.contains("FILTER_COLUMNS"), "the report repository should carry the filterable-column allowlist");
        assertTrue(repository.contains("SELECT * FROM (\").append(QUERY).append(\") AS \\\"REPORT_DATA\\\" WHERE"),
                "conditions should wrap the report query");
        assertTrue(repository.contains("SELECT COUNT(*) AS \\\"REPORT_COUNT\\\" FROM ("),
                "the count alias must be quoted - PostgreSQL folds an unquoted alias to lower case and the case-sensitive read misses it");
        assertTrue(repository.contains("\"GTE\", \">=\""), "range operators should be whitelisted");
        String controller = codeOf("gen/ordersbycustomer/api/reports/OrdersByCustomerController.java");
        assertTrue(controller.contains("exportCsv(@Body Map<String, Object> filter)"), "export should honor the active filters");

        // Frontend: the generated report page carries typed column metadata and the filter machinery.
        // It shares the Java's sanitized folder ("ordersbycustomer"), never the report file's own
        // case-preserved name - two folders on a case-sensitive filesystem, so the reports store
        // listed the report twice (#7889).
        assertFalse(generationFolders().contains("OrdersByCustomer"), "the report page must not get a case-preserved folder of its own");
        String page = contentOf("gen/ordersbycustomer/reports/OrdersByCustomer/report.js");
        assertTrue(page.contains("reportColumns"), "the report page should embed the typed column metadata");
        assertTrue(page.contains("{ key: 'Customer', kind: 'text', align: 'left'"),
                "the joined dimension should be a left-aligned text column");
        assertTrue(page.contains("kind: 'number'"), "the aggregate measures should be number columns");
        assertTrue(page.contains("operator: 'GTE'") && page.contains("operator: 'CONTAINS'"),
                "the page should build range and case-insensitive contains conditions");
        assertTrue(repository.contains("LIKE :\").append(marker).append(\" ESCAPE '!'\")"),
                "the report repository should apply CONTAINS as a lower-cased, escaped LIKE (#8431)");
        String view = contentOf("gen/ordersbycustomer/reports/OrdersByCustomer/index.html");
        // The filters are the manage list's (#7390): a Filter menu that picks a column and edits it,
        // and a chip per filter in force that edits or removes it.
        assertTrue(view.contains("x-h-popover-trigger.chevron=\"filterOpen\"") && view.contains("@click=\"applyFilterDraft()\""),
                "the report view should carry the Filter menu");
        assertTrue(view.contains("x-for=\"chip in activeFilterChips\"") && view.contains("@click=\"removeFilter(chip.key)\""),
                "the report view should show the filters in force as removable chips");
        assertTrue(view.contains("alignClass(col)") && view.contains("cellText(col, row)"),
                "the report table should align and format cells from the column metadata");
        // The page shape of #7390: one action row whose Chart / Table switch is the icon-only group
        // every browse page carries (#7837), with Export / Print under More actions.
        assertTrue(
                view.contains("x-model=\"view\"") && view.contains("x-h-button-group-radio=\"'chart'\"")
                        && view.contains("x-h-button-group-radio=\"'table'\""),
                "the chart report should switch views through one button group");
        assertTrue(
                view.contains("x-h-menu-trigger.dropdown") && view.contains("@click=\"exportCsv('all')\"")
                        && view.contains("@click=\"exportCsv('page')\"") && view.contains("@click=\"printReport('all')\"")
                        && view.contains("@click=\"printReport('page')\""),
                "Export and Print should sit in the More actions menu, each with an All records / Current page choice (#8434)");
        assertTrue(view.contains("@click=\"refresh()\"") && view.contains("updatedTime()"),
                "the report should carry the Refresh with its Updated stamp");
        assertTrue(page.contains("conditions.length ? 'no-results' : 'empty'"),
                "rows excluded by the column filters should read as no match, not as an empty report");
        assertTrue(
                page.contains("this.actionError = App.services.apiErrors.refusalMessageFor(e, T(")
                        && page.contains(".messages.error.exportFailed', 'Could not export the data.'))"),
                "a failed export should be shown beside the rows rather than lost in the error state");
        assertTrue(page.contains("align: 'right'"), "decimal measures should be right-aligned");
        assertTrue(page.contains("pattern: '### ### ### ##0.00'"), "the page metadata should carry the money pattern for decimal columns");
        assertTrue(page.contains("limit: 20"), "an ordinary report should page in twenties");

        // A circular chart is sliced by the dimension, so its values are named by the legend alone -
        // on whatever the series count - and each legend entry carries the slice's share of the
        // measure total. The in-slice data label stays off for pie/doughnut: the chart library prints
        // the raw measure there with a percent sign, which turned a 336-hour sum into "336%".
        assertTrue(page.contains("chartType: 'doughnut'"), "the chart report page should carry its chart type");
        assertTrue(page.contains("legend: true") && page.contains("dataLabels: false"),
                "a doughnut should keep its legend and drop the raw-value-as-percentage slice label");
        assertTrue(page.contains("shareLabels(labels, data[0])"), "doughnut legend entries should carry the slice share");
        // ... with the separators of the user's Number pattern, not a fixed dot (#9155): the page's own
        // shareLabels, run over the shipped format.js with "1.234,56" chosen.
        assertEquals("North - 4,2%|South - 96%", sliceShares(page, "#.##0,00"));
        assertTrue(page.contains(".defaults.yes'"), "a boolean dimension should read Yes/No in the chart, not true/false");

        // A project generated before #7889 holds the statement's page in the case-preserved folder;
        // the regeneration removes it, and the folders it leaves empty, rather than keep a duplicate.
        this.repository.createResource(PROJECT_PATH + "/gen/OrderStatement/reports/OrderStatement/index.html",
                "<html></html>".getBytes(StandardCharsets.UTF_8));

        // A statement's rows ARE its structure, so its page fetches the whole statement rather than
        // splitting a balance sheet across pages.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(payload)
                                                 .when()
                                                 .post("/services/ide/generate/model/" + WORKSPACE + "/" + PROJECT
                                                         + "?path=OrderStatement.report")
                                                 .then()
                                                 .statusCode(201));
        assertFalse(generationFolders().contains("OrderStatement"),
                "the regeneration should remove the retired case-preserved page folder");
        String statementPage = contentOf("gen/orderstatement/reports/OrderStatement/report.js");
        assertTrue(statementPage.contains("limit: 500"), "a statement page should fetch the whole line structure at once");
        assertTrue(statementPage.contains("{ key: 'Code', kind: 'text'") && statementPage.contains("{ key: 'Amount', kind: 'number'"),
                "the statement page should carry the Code / Label / Amount column metadata");
        // The parameter inputs are named from the report's catalog, as its title and columns are (#7390).
        assertTrue(statementPage.contains("{ name: 'fromDate', tId: 'paramFromDate'"),
                "a report parameter should carry the catalog key of its label");
        assertTrue(contentOf("i18n/en-US/OrderStatement.report.json").contains("\"paramFromDate\": \"From Date\""),
                "the report's catalog should hold each parameter's label");
    }

    @Test
    void regeneration_scrubs_stale_model_files() {
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        assertTrue(resource("countries.csvim").exists(), "seed output should exist after the first generation");

        writeIntent(INTENT_YAML.substring(0, INTENT_YAML.indexOf("seeds:")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("scrubbed", hasItems("countries.csvim", "countries.csv")));

        assertTrue(!resource("countries.csvim").exists(), "removing the seed block should scrub the stale .csvim");
        assertTrue(!resource("countries.csv").exists(), "removing the seed block should scrub the stale .csv");
        assertTrue(resource("orders.edm").exists(), "still-declared slices must survive the scrub");
        assertTrue(resource("app.intent").exists(), "the scrub must never touch the intent source itself");
    }

    @Test
    void generate_rejects_invalid_intents_with_the_issue_list() {
        writeIntent("entities:\n  - name: A\n    fields:\n      - { name: x, type: nosuchtype }\n");
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasItem("entity [A] field [x] has unknown type [nosuchtype]")));
    }

    /**
     * A GENERATION-time refusal leaves the workspace as it found it (dirigible #7227).
     *
     * <p>
     * The generators run in {@code @Order}, so a check in a late one is reached only after the earlier
     * ones have written into the project - and the 422 goes straight to the caller, past the
     * stale-output scrub. The reported case is the cross-model {@code relation.field} check at
     * {@code @Order(350)}, whose whole justification is that skipping the resolver would leave the BPMN
     * with a {@code Resolve<...>} service task whose handler nothing generated: the {@code .bpmn} is
     * written at 300 from the lookup-free resolver convention, which yields that task whether or not
     * the owner declares the field, so the refusal itself used to leave behind exactly the artefact it
     * was justified by. Nothing is written now - the state a parse-time refusal leaves.
     */
    @Test
    void a_generation_time_refusal_leaves_no_model_files_behind() {
        // The owner model has to really exist for the check to be reachable at all: an unresolvable
        // `uses` is a different refusal, one raised before any owner property list is read. It is
        // written by hand, in a project of its own, rather than generated from a sibling intent - the
        // shared dependency project is where the bootstrap test needs a model to be ABSENT, and one
        // test's owner model is the other test's precondition.
        repository.createResource(OWNER_PROJECT_PATH + "/partners.model", CROSS_MODEL_OWNER_MODEL.getBytes(StandardCharsets.UTF_8));
        writeIntent(UNKNOWN_CROSS_MODEL_FIELD_INTENT);

        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues", hasItem(containsString("Mobile"))));

        assertFalse(resource("Send.bpmn").exists(),
                "the refused pass must leave no .bpmn - the dangling Resolve<...> task is the artefact it exists to prevent");
        assertFalse(resource("billing.edm").exists(), "nor the .edm an earlier generator had already written");
        assertFalse(resource("billing.model").exists(), "nor its .model twin");
        assertFalse(resource("billing.settings").exists(), "nor the settings the pass scaffolded on its way in");
    }

    /** The owner half as its own project generated it: a Customer with an e-mail and no mobile. */
    private static final String CROSS_MODEL_OWNER_MODEL = """
            {
              "model": {
                "entities": [
                  {
                    "name": "Customer",
                    "perspectiveName": "Customer",
                    "dataName": "PARTNERS_CUSTOMER",
                    "properties": [
                      { "name": "Id", "dataName": "ID", "dataType": "INTEGER", "dataPrimaryKey": "true" },
                      { "name": "Name", "dataName": "NAME", "dataType": "VARCHAR" },
                      { "name": "Email", "dataName": "EMAIL", "dataType": "VARCHAR" }
                    ]
                  }
                ]
              }
            }
            """;

    /** A task form showing a cross-model field the owner model does not declare. */
    private static final String UNKNOWN_CROSS_MODEL_FIELD_INTENT = """
            name: billing
            uses:
              - { model: partners }
            entities:
              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 100 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer, model: partners, required: true }
            processes:
              - name: Send
                trigger: { onCreate: Invoice }
                steps:
                  - { name: send, kind: userTask, args: { assignee: clerk, form: SendInvoice } }
                  - { name: done, kind: end }
            forms:
              - name: SendInvoice
                forEntity: Invoice
                fields: [number, Customer, Customer.mobile]
                actions: [send]
            """;

    @Test
    void calculated_field_action_emits_an_imports_backed_callout_in_the_repository() {
        // A field can be computed server-side by a hand-written CalculatedField action instead of a
        // neutral expression; the owning entity declares the Java import so the generated repository
        // references the action by simple name (the implementation is hand-added under custom/).
        writeIntent("""
                name: invoicing
                entities:
                  - name: Invoice
                    imports: |
                      import custom.invoicing.InvoiceNumberAction;
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string,  length: 100, calculatedActionOnCreate: InvoiceNumberAction }
                      - { name: total,  type: decimal, precision: 18, scale: 2 }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        // The .model carries the action attribute on the property and the Base64-encoded imports on the
        // entity (the same importsCode the EDM editor's Imports tab produces).
        String model = contentOf("invoicing.model");
        assertTrue(model.contains("\"calculatedActionOnCreate\": \"InvoiceNumberAction\""),
                "the model property should carry the calculated-action class");
        assertTrue(model.contains("\"importsCode\""), "the model entity should carry the (Base64) custom imports");

        // The Java DAO template injects the imports and emits the action call-out
        // (Beans.get(...).calculate).
        generateFromModel("template-application-dao-java/template/template.js", "invoicing.model");
        String repository = codeOf("gen/invoicing/data/invoice/InvoiceRepository.java");
        assertTrue(repository.contains("import custom.invoicing.InvoiceNumberAction;"),
                "the entity Imports should be injected into the generated repository");
        assertTrue(repository.contains("import org.eclipse.dirigible.sdk.component.Beans;"),
                "Beans should be imported for the action call-out");
        assertTrue(repository.contains("entity.Number = Beans.get(InvoiceNumberAction.class).calculate(entity);"),
                "the calculated field should be assigned by calling the action via Beans");
    }

    @Test
    void a_declared_phase_gives_an_enrichment_its_own_channel_a_posting_can_bind() {
        // #6929: the costing listener computes CostValue from a moving-average pool and writes it back
        // WITHOUT an event (an enrichment must not re-fire the onUpdate consumers), so a posting bound
        // to onCreate raced it and could post a journal entry for a null amount with every step green.
        // The phase is that write's own channel: the listener announces it through the generated
        // repository, and the posting binds the announcement instead of the insert.
        writeIntent("""
                name: inventory
                entities:
                  - name: Account
                    kind: setting
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                  - name: PostingRule
                    kind: setting
                    fields:
                      - { name: id,           type: integer, primaryKey: true, generated: true }
                      - { name: documentType, type: string }
                    relations:
                      - { name: CostOfSalesAccount, kind: manyToOne, to: Account }
                      - { name: InventoryAccount,   kind: manyToOne, to: Account }
                  - name: StockMovement
                    phases: [costed]
                    fields:
                      - { name: id,        type: integer, primaryKey: true, generated: true }
                      - { name: movedOn,   type: date }
                      - { name: costValue, type: decimal, precision: 18, scale: 2 }
                  - name: JournalEntry
                    fields:
                      - { name: id,        type: integer, primaryKey: true, generated: true }
                      - { name: entryDate, type: date }
                    relations:
                      - { name: StockMovement, kind: manyToOne, to: StockMovement }
                  - name: JournalEntryItem
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: debit,  type: decimal, precision: 18, scale: 2 }
                      - { name: credit, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                      - { name: Account,      kind: manyToOne, to: Account, required: true }
                postings:
                  - name: cogsPosting
                    event: { onPhase: StockMovement, phase: costed }
                    creates: JournalEntry
                    backReference: StockMovement
                    map: { entryDate: movedOn }
                    rule: { entity: PostingRule, match: { documentType: "Goods Issue" } }
                    items:
                      - { Account: rule(costOfSalesAccount), debit: "CostValue" }
                      - { Account: rule(inventoryAccount), credit: "CostValue" }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        assertTrue(contentOf("inventory.model").contains("\"phases\": \"costed\""),
                "the declared phase must reach the .model - it is what the DAO template turns into announceCosted");

        // The write half: one targeted write carries the enrichment AND the announcement, so the value
        // and the notice commit together and no consumer can observe one without the other.
        generateFromModel("template-application-dao-java/template/template.js", "inventory.model");
        String repository = codeOf("gen/inventory/data/stockmovement/StockMovementRepository.java");
        assertTrue(repository.contains("public int announceCosted(Object id, java.util.Map<String, Object> values)"),
                "the repository should expose the declared phase as a method, so a typo is a compile error: " + repository);
        assertTrue(repository.contains("updateProperties(id, values, \"" + PROJECT + "-StockMovement-StockMovement-costed\")"),
                "the announcement must ride the enrichment write, on the phase's own topic: " + repository);
        assertFalse(codeOf("gen/inventory/data/journalentry/JournalEntryRepository.java").contains("announce"),
                "an entity that declares no phase must generate exactly what it always did");

        // The read half: the posting listens on the phase topic, not on the insert.
        generateFromModel("template-application-events-java/template/template.js", "inventory.glue");
        String posting = contentOf("gen/events/inventory/CogsPostingPosting.java");
        assertTrue(posting.contains("return \"" + PROJECT + "-StockMovement-StockMovement-costed\";"),
                "the posting must bind the enrichment moment, not the raw insert: " + posting);
    }

    @Test
    void editable_task_form_fields_are_coerced_to_their_java_type_on_write_back() {
        // A BPM task form opts fields back to editable; on completion the generated Writer persists them,
        // coercing each from its process variable to the entity's Java type
        // (date/timestamp/number/boolean),
        // not a raw toString. A single-action form needs no decision, so the rule doesn't apply here.
        writeIntent("""
                name: orders
                entities:
                  - name: SalesOrder
                    fields:
                      - { name: id,        type: integer,  primaryKey: true, generated: true }
                      - { name: shippedOn, type: date }
                      - { name: shippedAt, type: timestamp }
                      - { name: quantity,  type: integer }
                      - { name: approved,  type: boolean }
                processes:
                  - name: Approve
                    trigger: { onCreate: SalesOrder }
                    steps:
                      - { name: review, kind: userTask, args: { assignee: approver, form: ReviewOrder } }
                      - { name: done,   kind: end }
                forms:
                  - name: ReviewOrder
                    forEntity: SalesOrder
                    fields: [shippedOn, shippedAt, quantity, approved]
                    editable: [shippedOn, shippedAt, quantity, approved]
                    actions: [approve]
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "orders.glue");

        String writer = codeOf("gen/events/orders/ApproveReviewWrite.java");
        assertTrue(writer.contains("class ApproveReviewWrite implements JavaDelegate"),
                "a user task with editable fields should generate a Writer JavaDelegate");
        assertTrue(writer.contains("values.put(\"ShippedOn\", java.time.LocalDate.parse(ShippedOnValue.toString().trim()));"),
                "a date editable should be coerced with LocalDate.parse");
        assertTrue(writer.contains("values.put(\"ShippedAt\", java.time.Instant.parse(ShippedAtValue.toString().trim()));"),
                "a timestamp editable should be coerced with Instant.parse");
        assertTrue(writer.contains("((Number) QuantityValue).intValue()"), "an integer editable should be coerced to int");
        assertTrue(writer.contains("Boolean.valueOf(ApprovedValue.toString().trim())"),
                "a boolean editable should be coerced with Boolean.valueOf");
        // The coerced key is hoisted into a local rather than inlined into the call, because the reload
        // that builds the published payload needs the same id - so both halves are asserted.
        assertTrue(writer.contains("Object id = ((Number) key).intValue();") && writer.contains("repository.updateAuthored(id, values)"),
                "the writer must persist the edited columns in one targeted multi-column write");
        assertFalse(writer.contains("updateWithoutEvent"),
                "the writer must NOT full-row merge (updateWithoutEvent) - that reverts concurrent writes to unedited columns");

        // What a reviewer edits in the task form is a PERSON's change, so it must be observable: while
        // the write was silent, no notifications:/integrations:/outbound: consumer could see it, and the
        // edits only reached anything by accident - when an unrelated setter on the same task happened
        // to sweep them into its own reload. Deferred, because a consumer re-loads on receive and would
        // otherwise race the rest of the BPMN chain.
        assertTrue(writer.contains("Producer.sendToTopicDurable(\"" + PROJECT + "-SalesOrder-SalesOrder-updated\", payload)"),
                "the writer must publish the entity's -updated topic, got: " + writer);
        assertTrue(writer.contains("Process.executeAfterCommit("), "the publish must be deferred to after the BPMN chain commits");
        int write = writer.indexOf("repository.updateAuthored(id, values)");
        // the LAST load: the first is the pre-write one the edits are validated on (#7552)
        int reload = writer.lastIndexOf("repository.findById(id)");
        assertTrue(write > 0 && write < reload, "the payload must be re-loaded AFTER the write, not from a pre-write snapshot");
        // The edits are held to the entity's own rules - its controller's validation - BEFORE anything is
        // written, and a refusal is the client validation the inbox answers with a 400 (#7552).
        int validate = writer.indexOf("SalesOrderController.validate(edited);");
        assertTrue(validate > 0 && validate < write, "the edited row must be validated before the targeted write, got: " + writer);
        assertTrue(writer.contains("throw new ValidationException(refusal.getReason(), refusal);"),
                "a refusal must surface as the client validation the inbox reports");
    }

    @Test
    void numbering_stamp_publishes_the_stamped_document_number() {
        // number: { stampOn: issue } replaces the create-time UUID placeholder at the issue step. The
        // number is the document's identity to everything outside the system, so an integration or a
        // notification quoting it needs the write to be observable - it was not.
        // The descriptor comes from the FIELD alone (NumberingSupport keys on stampOn: issue), so no
        // process is needed here - the author wires the delegate at whichever step issues the document.
        writeIntent("""
                name: orders
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                      - { name: number, type: string, length: 100, number: { series: Sales Invoice, stampOn: issue } }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-events-java/template/template.js", "orders.glue");

        String stamp = contentOf("gen/events/orders/SalesInvoiceNumberStamp.java");
        assertTrue(stamp.contains("DocumentNumbers.next(\"Sales Invoice\")"), "the stamp must allocate from the declared series");
        assertTrue(stamp.contains("Producer.sendToTopicDurable(\"" + PROJECT + "-SalesInvoice-SalesInvoice-updated\", payload)"),
                "the stamp must publish the entity's -updated topic - the raw perspective, not the sanitized Java one, got: " + stamp);
        assertTrue(stamp.contains("Process.executeAfterCommit("), "the publish must be deferred to after the BPMN chain commits");
        int write = stamp.indexOf("repository.updateProperty(id, \"Number\", number)");
        // Anchored on the assignment: the delegate ALSO reads the row before the write, to skip an
        // already-stamped document, and a bare findById(id) would find that guard read instead.
        int reload = stamp.indexOf("stamped = repository.findById(id)");
        assertTrue(write > 0 && write < reload, "the payload must carry the stamped number, so it is re-loaded AFTER the write");
    }

    @Test
    void a_number_stamped_on_issue_reads_as_the_draft_marker_until_it_is_stamped() {
        // Until the issue step stamps it, a stampOn: issue number holds a UUID placeholder - a storage
        // detail every surface printed as if it were the number: the approval task form, the list, the
        // picker of a record referencing the document and its show: column (issue #7722). Each of them
        // now renders it through HarmoniaFormat.documentNumber, which prints the draft marker instead.
        writeIntent("""
                name: drafts
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, length: 100, number: { series: Sales Invoice, stampOn: issue } }
                      - { name: date, type: date }
                  - name: Payment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: invoice, kind: manyToOne, to: SalesInvoice, show: [number] }
                processes:
                  - name: Approval
                    trigger: { onCreate: SalesInvoice }
                    steps:
                      - { name: approve, kind: userTask, args: { assignee: manager, form: ApproveInvoice } }
                      - { name: done, kind: end }
                forms:
                  - name: ApproveInvoice
                    forEntity: SalesInvoice
                    fields: [number, date]
                    actions: [approve]
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "drafts.model");
        generateFromModel("template-form-builder-harmonia/template/template.js", "ApproveInvoice.form");

        String taskForm = contentOf("gen/ApproveInvoice/forms/ApproveInvoice/index.html");
        assertTrue(taskForm.contains("x-text=\"HarmoniaFormat.documentNumber(model.Number) || '—'\""),
                "the approval form must show the number through the draft marker: " + taskForm);
        String invoiceListView = contentOf("gen/drafts/views/SalesInvoice/SalesInvoice-manage-list.html");
        assertTrue(invoiceListView.contains("window.HarmoniaFormat.documentNumber(row.Number)"),
                "the invoice list cell must show the number through the draft marker");
        assertTrue(invoiceListView.contains("window.HarmoniaFormat.documentNumber(selected?.Number)"),
                "and so must the record sheet beside it");
        assertTrue(
                contentOf("gen/drafts/js/components/pages/Payment/PaymentFormPage.js").contains(
                        "text: window.HarmoniaFormat.documentNumber(e.Number)"),
                "the payment's invoice picker must label its options the same way");
        // ...and the app-test manifest says so, or the generic crud flow waits for an option named by
        // the UUID the picker no longer shows (#7823)
        String manifest = contentOf("drafts.test").replaceAll("\\s", "");
        assertTrue(manifest.matches("(?s).*\"name\":\"Invoice\",[^{}]*\"labelDocumentNumber\":true[^{}]*\"labelFrom\":\"Number\".*"),
                "the manifest must mark the invoice relation's label as a document number: " + manifest);

        // The generated pages, run over the shipped shell runtime: an unissued invoice reads as the
        // marker in the invoice list's export and in the payment list's lookup, a stamped one by its
        // number.
        String placeholder = "3f2a1c9e-1111-4222-8333-444455556666";
        String invoiceList = contentOf("gen/drafts/js/components/pages/SalesInvoice/SalesInvoiceManageListPage.js");
        assertEquals("(draft)|SI-0000001",
                runGeneratedPage(invoiceList, "SalesInvoiceManageListPage",
                        "const col = page.exportColumns.find(c => c.name === 'Number');" + " return page.exportCell({ Number: '"
                                + placeholder + "' }, col) + '|' + page.exportCell({ Number: 'SI-0000001' }, col);"));
        String paymentList = contentOf("gen/drafts/js/components/pages/Payment/PaymentManageListPage.js");
        assertEquals("(draft)|SI-0000001",
                runGeneratedPage(paymentList, "PaymentManageListPage",
                        "page.items = [{ Invoice: 1 }, { Invoice: 2 }]; await page.loadLookups();"
                                + " return page.lookupText('Invoice', 1) + '|' + page.lookupText('Invoice', 2);",
                        "[{ Id: 1, Number: '" + placeholder + "' }, { Id: 2, Number: 'SI-0000001' }]"));
    }

    @Test
    void a_url_field_is_a_link_on_the_review_task_form_the_record_page_and_the_list() {
        // format: url (issue #9249): the thing a reviewer has to look at is one click away - a link that
        // opens in a new tab on the read-only task form, the record's preview and the list cell. A
        // stored value that is no http(s) address (a row written before the format, a javascript: one)
        // never becomes a link: the shipped linkHref answers null for it and the page prints the text.
        writeIntent("""
                name: reviews
                entities:
                  - name: ChangeRequest
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: title, type: string, length: 200 }
                      - { name: requestUrl, type: string, length: 2000, format: url }
                processes:
                  - name: Review
                    trigger: { onCreate: ChangeRequest }
                    steps:
                      - { name: review, kind: userTask, args: { assignee: manager, form: ReviewRequest } }
                      - { name: done, kind: end }
                forms:
                  - name: ReviewRequest
                    forEntity: ChangeRequest
                    fields: [title, requestUrl]
                    actions: [approve]
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-ui-harmonia-java/template/template.js", "reviews.model");
        generateFromModel("template-form-builder-harmonia/template/template.js", "ReviewRequest.form");

        String taskForm = contentOf("gen/ReviewRequest/forms/ReviewRequest/index.html");
        assertTrue(taskForm.contains(":href=\"linkHref('RequestUrl')\" target=\"_blank\" rel=\"noopener noreferrer\""),
                "the review form must show the URL as a link that opens in a new tab: " + taskForm);
        assertTrue(taskForm.contains("x-show=\"!linkHref('RequestUrl')\""), "and print a value that is no address as text");
        assertFalse(taskForm.contains("linkHref('Title')"), "a plain string stays text");
        assertTrue(contentOf("gen/ReviewRequest/forms/ReviewRequest/form.js").contains("linkHref(property) {"),
                "the standalone task form carries its own linkHref");
        assertTrue(contentOf("gen/reviews/views/ChangeRequest/ChangeRequest-form.html").contains(
                ":href=\"linkHref(loadedRecord?.RequestUrl)\""), "the record's preview must show the URL as a link");
        assertTrue(contentOf("gen/reviews/views/ChangeRequest/ChangeRequest-manage-list.html").contains(
                ":href=\"linkHref(row.RequestUrl)\" target=\"_blank\" rel=\"noopener noreferrer\" class=\"underline\" data-row-control"),
                "the list cell must show the URL as a link that does not also open the row");

        String list = contentOf("gen/reviews/js/components/pages/ChangeRequest/ChangeRequestManageListPage.js");
        assertEquals("https://github.com/eclipse-dirigible/dirigible/pull/1|null|null|null",
                runGeneratedPage(list, "ChangeRequestManageListPage",
                        "return [' https://github.com/eclipse-dirigible/dirigible/pull/1 ', 'javascript:alert(1)', 'github.com/x', null]"
                                + ".map(v => String(page.linkHref(v))).join('|');"));
    }

    @Test
    void numbering_partitions_the_default_company_by_the_relations_init() {
        // A per: Company series where Company carries init: 1 (issue #7101). The init is a DATABASE
        // default the insert applies - AFTER a stampOn: create number is drawn off the entity as the
        // caller handed it in, so the default company's documents resolved to the series' base row ("")
        // and the second company's partition, materialized from that base row, started where the default
        // company left off (VAC0000009 for both). Both stamp paths must resolve a null FK to the init -
        // the create path by reading a FK the repository has ALREADY defaulted (#7147), the issue path,
        // whose row comes back from the database, by the descriptor's own fallback.
        writeIntent("""
                name: vacations
                entities:
                  - name: Company
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: VacationRequest
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, length: 100, number: { series: Vacation Request, per: Company, stampOn: create } }
                    relations:
                      - { name: Company, kind: manyToOne, to: Company, init: 1 }
                  - name: PurchaseInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, length: 100, number: { series: Purchase Invoice, per: Company, stampOn: issue } }
                    relations:
                      - { name: Company, kind: manyToOne, to: Company, init: 1 }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-application-dao-java/template/template.js", "vacations.model");
        generateFromModel("template-application-events-java/template/template.js", "vacations.glue");

        String repository = codeOf("gen/vacations/data/vacationrequest/VacationRequestRepository.java");
        int defaulted = repository.indexOf("entity.Company = Integer.valueOf(\"1\");");
        int allocation = repository.indexOf("entity.Number = nextNumberNumber(");
        assertTrue(defaulted >= 0, "save() must assign the relation's init default before anything reads the FK: " + repository);
        assertTrue(allocation > defaulted,
                "the create-time allocator must partition by a Company the write has already defaulted, never by the base row: "
                        + repository);
        // The repository's next<Field>Number is the one draw (#9322); the create path hands it the
        // partition of the FK as save() left it.
        assertTrue(repository.contains("DocumentNumbers.next(\"Vacation Request\", partition,"),
                "the repository's draw must allocate from the declared series: " + repository);
        assertTrue(
                repository.contains(
                        "entity.Number = nextNumberNumber(org.eclipse.dirigible.sdk.numbering.DocumentNumbers.partition(entity.Company));"),
                "one mechanism owns the default - the allocator carries no second copy of the init value: " + repository);

        String stamp = codeOf("gen/events/vacations/PurchaseInvoiceNumberStamp.java");
        String invoiceRepository = codeOf("gen/vacations/data/purchaseinvoice/PurchaseInvoiceRepository.java");
        assertTrue(invoiceRepository.contains("DocumentNumbers.next(\"Purchase Invoice\", partition,"),
                "the stamp's draw must allocate from the declared series: " + invoiceRepository);
        assertTrue(
                stamp.contains("repository.nextNumberNumber(org.eclipse.dirigible.sdk.numbering.DocumentNumbers.partition("
                        + "(entity.Company == null ? \"1\" : entity.Company)))"),
                "the issue-time stamp must resolve the partition exactly as the create-time allocator does: " + stamp);
    }

    @Test
    void an_editable_relation_renders_a_record_picker_and_writes_the_chosen_foreign_key() {
        // The "a person picks the related record" fallback, INSIDE the process: `editable` accepts a
        // to-one relation, so the officer chooses the driver on the task form instead of the flow
        // needing a second user action on a separate entity form. The two generated halves are the
        // picker (whose option list is located by the process variables the trigger seeds - this layer
        // never spells a controller path) and the write-back of the chosen id into the FK column.
        writeIntent("""
                name: fines
                entities:
                  - name: Driver
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Fine
                    fields:
                      - { name: id,      type: integer, primaryKey: true, generated: true }
                      - { name: vehicle, type: string }
                    relations:
                      - { name: driver, kind: manyToOne, to: Driver }
                processes:
                  - name: Identify
                    trigger: { onCreate: Fine }
                    steps:
                      - { name: identify, kind: userTask, args: { assignee: officer, form: IdentifyDriver } }
                      - { name: done,     kind: end }
                forms:
                  - name: IdentifyDriver
                    forEntity: Fine
                    fields: [vehicle, driver]
                    editable: [driver]
                    actions: [identify]
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        String form = contentOf("IdentifyDriver.form");
        assertTrue(form.contains("\"controlId\": \"input-select\""), "an editable relation should render as a picker, not a text input");
        assertTrue(form.contains("\"model\": \"Driver\""), "the picker binds the FK property, which is what the Writer persists");
        assertTrue(form.contains("\"options\": \"__DriverEntityUrl\""),
                "the option list is located by the trigger-seeded process variable, never by a path baked in here");
        assertTrue(form.contains("\"optionLabel\": \"__DriverEntityLabel\"") && form.contains("\"optionValue\": \"Id\""), form);
        assertFalse(form.contains("/services/java/"), "an intent generator must not emit a template-engine path: " + form);

        generateFromModel("template-application-events-java/template/template.js", "fines.glue");
        String writer = contentOf("gen/events/fines/IdentifyIdentifyWrite.java");
        assertTrue(writer.contains("Object DriverValue = execution.getVariable(\"Driver\");"),
                "the chosen id arrives as the FK's own process variable");
        assertTrue(writer.contains("values.put(\"Driver\", DriverValue instanceof Number ? ((Number) DriverValue).intValue()"),
                "the FK is the target's integer key, so it rides the Writer's existing integer coercion: " + writer);
        assertTrue(writer.contains("Object id = ((Number) key).intValue();") && writer.contains("repository.updateAuthored(id, values)"),
                "the picked relation is persisted by the same targeted multi-column write as any other editable");

        // The task form's own runtime: the picker is registered so the options are loaded from that
        // variable, and its FK is left holding the id rather than being overwritten with the record's
        // name (which is what a read-only relation gets, and would make the write-back submit a name).
        generateFromModel("template-form-builder-harmonia/template/template.js", "IdentifyDriver.form");
        String page = contentOf("gen/IdentifyDriver/forms/IdentifyDriver/index.html");
        assertTrue(page.contains("urlVar: '__DriverEntityUrl'"), "the picker must be registered with its locator: " + page);
        assertTrue(page.contains("x-h-select"), "the picker renders through the Harmonia select contract");
    }

    /**
     * Lifecycle-aware aggregates (#6645): a status nomenclature classified with {@code stage:} makes an
     * aggregating report count the LIVE rows only - so a draft or voided document stops inflating every
     * total - while a report that is about the lifecycle opts out with {@code scope: all}. Statuses are
     * named symbolically throughout, which is what stops an id shift from silently retargeting a guard.
     */
    @Test
    void lifecycle_aware_reports_scope_aggregates_to_the_live_statuses() {
        writeIntent("""
                name: billing
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 40 }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: issuedOn, type: date }
                      - { name: total, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: DRAFT }
                transitions:
                  - name: VoidInvoice
                    forEntity: Invoice
                    from: [ISSUED]
                    setStatus: VOIDED
                reports:
                  # No scope: an aggregation over a stage-classified lifecycle defaults to live.
                  - name: RevenueByMonth
                    source: Invoice
                    dimensions: ["month(issuedOn)"]
                    measures: ["sum(total)"]
                  # This one IS about the lifecycle, so it keeps every row.
                  - name: InvoicesByStatus
                    source: Invoice
                    scope: all
                    dimensions: [Status]
                    measures: ["count(*)"]
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT, stage: draft }
                      - { id: 3, name: ISSUED, stage: live }
                      - { id: 7, name: PAID, stage: live }
                      - { id: 9, name: VOIDED, stage: void }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 // Everything resolved, so Generate reports no notes.
                                                 .body("warnings", hasSize(0)));

        String revenue = contentOf("RevenueByMonth.report");
        assertTrue(revenue.contains("WHERE Invoice.\\\"INVOICE_STATUS\\\" IN (3, 7)"),
                "the unscoped aggregation should be restricted to the live statuses, got: " + revenue);
        String byStatus = contentOf("InvoicesByStatus.report");
        assertFalse(byStatus.contains("INVOICE_STATUS\\\" IN"), "scope: all must keep every row, got: " + byStatus);

        // The seed CSV carries data only - `stage` classifies the row, it is not a column.
        assertEquals("""
                INVOICE_STATUS_ID,INVOICE_STATUS_NAME
                1,DRAFT
                3,ISSUED
                7,PAID
                9,VOIDED
                """, contentOf("invoice-statuses.csv"));
        // Symbolic statuses reached the generated model as ids: the FK default and the transition guards.
        assertTrue(contentOf("billing.edm").contains("dataDefaultValue=\"1\""),
                "init: DRAFT should have resolved to the seed id on the status FK");
        String glue = contentOf("billing.glue");
        assertTrue(glue.contains("\"setStatus\": \"9\""), "setStatus: VOIDED should have resolved to the seed id, got: " + glue);
        assertTrue(glue.contains("\"3\""), "from: [ISSUED] should have resolved to the seed id, got: " + glue);
    }

    /**
     * The cheap half of #6645: with no {@code stage:} classification there is nothing to resolve a
     * scope against, so Generate reports the lifecycle-blind aggregate as a note instead of silently
     * emitting a query that counts drafts. This is the only signal the omission has - it must reach the
     * API.
     */
    @Test
    void generate_warns_when_an_aggregate_over_a_lifecycle_entity_has_no_scope() {
        writeIntent("""
                name: billing
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 40 }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                reports:
                  - name: Revenue
                    source: Invoice
                    measures: ["sum(total)"]
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 3, name: ISSUED }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("warnings", hasItem(containsString("neither declares `scope:` nor filters"))));
        assertFalse(contentOf("Revenue.report").contains("WHERE"), "with nothing to resolve, the query stays exactly as authored");
    }

    /** A well-formed Workbench-assistant request for one file of the test project. */
    private static String assistBody(String path) {
        return "{\"workspace\":\"" + WORKSPACE + "\",\"project\":\"" + PROJECT + "\",\"path\":\"" + path
                + "\",\"source\":\"package custom;\\n\",\"message\":\"implement it\",\"history\":[]}";
    }

    private void writeIntent(String yaml) {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(yaml.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, yaml.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void writeProjectFile(String fileName, String content) {
        String path = PROJECT_PATH + "/" + fileName;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private IResource resource(String fileName) {
        return repository.getResource(PROJECT_PATH + "/" + fileName);
    }

    /**
     * The folder names under the test project's {@code gen/}, as stored - compared by exact name, so a
     * case-only difference counts on a case-insensitive filesystem too.
     */
    private List<String> generationFolders() {
        return repository.getCollection(PROJECT_PATH + "/gen")
                         .getCollectionsNames();
    }

    /** A repository-absolute resource - {@link #resource(String)} is relative to the test project. */
    private IResource resourceOf(String path) {
        return repository.getResource(path);
    }

    /**
     * The legend entries a generated report page's {@code shareLabels} writes for two slices of 42 and
     * 958, run over the shipped {@code format.js} with the given Number pattern stored as the user's.
     */
    private static String sliceShares(String page, String numberPattern) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var window = this; var localStorage = { getItem: (k) => k === 'codbex.harmonia.format.number' ? '" + numberPattern
                            + "' : null }; var factory;"
                            + " var document = { addEventListener: (event, callback) => { if (event === 'alpine:init') callback(); } };"
                            + " var Alpine = { data: (name, f) => { factory = f; }, store: () => ({}) };"
                            + " var T = (key, fallback) => fallback; var App = { config: {}, services: {}, utils: {} };");
            context.eval("js", shellScript("services/format.js"));
            context.eval("js", page);
            return context.eval("js",
                    "const report = factory(); report.count = 2; report.rows = [{}, {}];"
                            + " report.shareLabels(['North', 'South'], { data: [42, 958] }).join('|')")
                          .asString();
        }
    }

    /**
     * Runs {@code body} against a generated Alpine page component - the page script evaluated over the
     * SHIPPED {@code format.js} and {@code basePage.js}, with every {@code App.services.api} read
     * answering {@code rows} - and returns what the body returns. {@code page} is the component
     * instance; the body may {@code await}.
     */
    private static String runGeneratedPage(String pageScript, String componentName, String body, String rows) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var window = this; var localStorage = { getItem: () => null }; var pages = {};" + " var addEventListener = () => {};"
                            + " var document = { addEventListener: (event, callback) => { if (event === 'alpine:init') callback(); } };"
                            + " var Alpine = { data: (name, factory) => { pages[name] = factory; }, store: () => ({}) };"
                            + " var App = { services: { api: { getAll: async () => " + rows + ", get: async () => " + rows
                            + ", post: async () => " + rows + " } } };");
            context.eval("js", shellScript("services/format.js"));
            context.eval("js", shellScript("components/pages/basePage.js"));
            context.eval("js", pageScript);
            context.eval("js", "var __result; (async () => { const page = pages['" + componentName + "'](); " + body
                    + " })().then(r => { __result = String(r); }, e => { __result = 'ERROR ' + e; });");
            return context.eval("js", "__result")
                          .asString();
        }
    }

    /**
     * Runs the SHIPPED reports store over a generated {@code config.js}, with {@code fetch} answering
     * the platform's readable-reports request with every report of the manifest but the named one (as
     * {@code /services/platform/reports?project=} answers a reader who may not read it), 403 for the
     * named report's requests and 200 for every other, and returns the listed reports as
     * {@code name|url|apiBase|widget label} lines, a {@code --} line, and the requested URLs, one per
     * line.
     */
    /**
     * Evaluates a generated {@code dashboardPage.js} and returns its baked custom widgets by name - the
     * file has to parse and run for the widgets to exist at all.
     */
    private static Map<String, Map<String, Object>> evaluateDashboardWidgets(String dashboardJs) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js", "var factory; var basePage = () => ({}); var Alpine = { data: (name, f) => { factory = f; } };"
                    + " var document = { addEventListener: (event, callback) => callback() };");
            context.eval("js", dashboardJs);
            String json = context.eval("js", "JSON.stringify(factory().customWidgets)")
                                 .asString();
            Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
            for (JsonElement widget : new Gson().fromJson(json, JsonArray.class)) {
                Map<String, Object> entry =
                        new Gson().fromJson(widget, new com.google.gson.reflect.TypeToken<Map<String, Object>>() {}.getType());
                byName.put((String) entry.get("name"), entry);
            }
            return byName;
        }
    }

    private static String runReportsStore(String config, String forbiddenReport) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var window = this; var App = {}; var stores = {}; var requested = [];"
                            + " var document = { addEventListener: (event, callback) => { if (event === 'alpine:init') callback(); } };"
                            + " var Alpine = { store: (name, definition) => { stores[name] = definition; } };"
                            + " var fetch = async (url) => { requested.push(url);"
                            + " if (url.indexOf('/services/platform/reports?') === 0) { return { ok: true, status: 200, json: async () =>"
                            + " App.config.reports.filter(r => r.name !== '" + forbiddenReport + "').map(r => ({ name: r.name })) }; }"
                            + " const status = url.indexOf('/" + forbiddenReport + "Controller') >= 0 ? 403 : 200;"
                            + " return { ok: status === 200, status, json: async () => ({ count: 0 }) }; };");
            context.eval("js", config);
            context.eval("js", shellScript("stores/reports.js"));
            context.eval("js",
                    "var __result; stores.reports.load().then(() => { __result = stores.reports.items"
                            + ".map(r => [r.name, r.url, r.apiBase, r.widget ? r.widget.label : ''].join('|')).join('\\n')"
                            + " + '\\n--\\n' + requested.join('\\n'); }, e => { __result = 'ERROR ' + e; });");
            return context.eval("js", "__result")
                          .asString();
        }
    }

    private static String runGeneratedPage(String pageScript, String componentName, String body) {
        return runGeneratedPage(pageScript, componentName, body, "[]");
    }

    /** A script of the shared shell runtime, as the platform ships it. */
    private static String shellScript(String path) {
        String resource = "/META-INF/dirigible/application-core/shell/js/" + path;
        try (java.io.InputStream in = IntentEngineIT.class.getResourceAsStream(resource)) {
            assertNotNull(in, "missing classpath resource " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private String contentOf(String fileName) {
        return new String(resource(fileName).getContent(), StandardCharsets.UTF_8);
    }

    /**
     * Generated source with its comments stripped - what the assertions in here are almost always
     * about.
     *
     * The templates carry long explanatory comments that necessarily name the very calls, topics and
     * primitives being asserted on ("...never a full-row updateWithoutEvent", "...publishes
     * -transitioned only once the document exists"). Matched against the raw file, a comment satisfies
     * a contains() the code does not, or trips an assertFalse() the code never earned - so editing a
     * comment can turn a correct generator red, or a broken one green. Read the code alone; assert on
     * prose with {@link #contentOf} where the prose is genuinely the point.
     */
    private String codeOf(String fileName) {
        return stripComments(contentOf(fileName));
    }

    /**
     * Removes Java comments, leaving string literals intact.
     *
     * Deliberately a scanner and not a regex: a generated endpoint URL ("http://...") or a JSON
     * template carries "//" inside a literal, and a line-comment regex would cut the rest of that line
     * away as if it were prose - silently deleting the very code an assertion is about.
     */
    private static String stripComments(String source) {
        StringBuilder code = new StringBuilder(source.length());
        boolean inLine = false;
        boolean inBlock = false;
        char quote = 0;
        for (int i = 0; i < source.length(); i++) {
            char current = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            if (inLine) {
                if (current == '\n') {
                    inLine = false;
                    code.append(current);
                }
            } else if (inBlock) {
                if (current == '*' && next == '/') {
                    inBlock = false;
                    i++;
                } else if (current == '\n') {
                    // Keep the line structure so reported offsets stay comparable to the file.
                    code.append(current);
                }
            } else if (quote != 0) {
                code.append(current);
                if (current == '\\' && next != 0) {
                    code.append(next);
                    i++;
                } else if (current == quote) {
                    quote = 0;
                }
            } else if (current == '/' && next == '/') {
                inLine = true;
                i++;
            } else if (current == '/' && next == '*') {
                inBlock = true;
                i++;
            } else {
                code.append(current);
                if (current == '"' || current == '\'') {
                    quote = current;
                }
            }
        }
        return code.toString();
    }

    /**
     * The index of the ONLY occurrence of an anchor - for assertions about the order of two statements.
     *
     * indexOf() answers with the first match and says nothing about a second, so an anchor that becomes
     * ambiguous (a call the generator now makes twice, in two different places, for two different
     * reasons) silently relocates the assertion to whichever came first. That is not a hypothetical:
     * the number stamp reads its row once to skip an already-stamped document and once more after the
     * write to build the payload, and a bare findById(id) anchor found the guard read. Fail at the
     * anchor instead, so the next such split is a message about the anchor rather than a mystery about
     * order.
     */
    private static int onlyIndexOf(String code, String anchor) {
        int first = code.indexOf(anchor);
        assertTrue(first >= 0, "anchor not found in the generated code: [" + anchor + "]");
        assertEquals(first, code.lastIndexOf(anchor), "anchor [" + anchor + "] occurs more than once - pick a more specific one");
        return first;
    }

    /**
     * One generated member method, from its signature to its closing brace - the first brace at the
     * member indentation, since every nested block is indented deeper.
     */
    private static String methodOf(String code, String signature) {
        int start = onlyIndexOf(code, signature);
        int end = code.indexOf("\n    }\n", start);
        assertTrue(end >= 0, "no closing brace after [" + signature + "] in the generated code");
        return code.substring(start, end);
    }

    /**
     * How many times a snippet occurs in the generated code - for the assertions whose point is that
     * something is emitted ONCE (two operands reading through the same relation share one load).
     */
    private static int occurrencesOf(String code, String snippet) {
        int count = 0;
        for (int at = code.indexOf(snippet); at >= 0; at = code.indexOf(snippet, at + snippet.length())) {
            count++;
        }
        return count;
    }

    /** Run a language template against a generated model through the real generation service. */
    private void generateFromModel(String templateModule, String modelFile) {
        String payload = "{\"template\":\"" + templateModule + "\",\"parameters\":{}}";
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(payload)
                                                 .when()
                                                 .post("/services/ide/generate/model/" + WORKSPACE + "/" + PROJECT + "?path=" + modelFile)
                                                 .then()
                                                 .statusCode(201));
    }

    private void assertEdmAndModel() {
        assertTrue(resource("orders.edm").exists(), "orders.edm should be generated");
        String edmXml = contentOf("orders.edm");
        for (String entityName : new String[] {"Country", "Customer", "Order", "OrderItem"}) {
            assertTrue(edmXml.contains("name=\"" + entityName + "\""), "EDM should declare entity [" + entityName + "]");
        }
        assertTrue(edmXml.contains("dataName=\"ORDERS_ORDER\""),
                "EDM dataName should be intent-prefixed (ORDERS_ORDER) to avoid reserved words and cross-project clashes");
        assertTrue(edmXml.contains("type=\"DEPENDENT\""),
                "EDM should mark OrderItem as DEPENDENT through its composition manyToOne to Order");
        assertTrue(edmXml.contains("relationshipName=\"OrderItem_Order\""),
                "relationshipName (the FK constraint name) should be <owner>_<target> like the Dirigible .model");
        assertTrue(edmXml.contains("relationshipEntityName=\"Order\"") && edmXml.contains("relationshipEntityPerspectiveName=\"Order\""),
                "FK property must carry relationshipEntityName + relationshipEntityPerspectiveName - the dropdown data-service URL is built from them");
        assertTrue(edmXml.contains("relationshipType=\"ASSOCIATION\"") && edmXml.contains("relationshipCardinality=\"n_1\""),
                "a non-composition manyToOne (e.g. Order->Customer) should be an ASSOCIATION with n_1 cardinality");
        assertTrue(edmXml.contains("name=\"Id\""), "property names should be PascalCase (Dirigible convention): id -> Id");
        assertTrue(edmXml.contains("auditType=\"NONE\""), "properties should carry auditType=\"NONE\" like Dirigible EDMs");
        assertTrue(edmXml.contains("isRequiredProperty=\"true\""),
                "a required field/FK should carry isRequiredProperty - the REST controller's required validation keys on it");
        assertTrue(edmXml.contains("widgetDropDownKey=\"Id\""),
                "dropdown key should be the target entity's actual PK property name, PascalCased (Id)");
        assertTrue(edmXml.contains("referenced=\"Customer\""), "EDM should carry the Order->Customer relation");
        assertTrue(edmXml.contains("dataName=\"CUSTOMER_COUNTRY\""),
                "Customer->Country FK should materialize as a CUSTOMER_COUNTRY column on Customer");
        // OrderApproval has trigger { onCreate: Order }, so Order gains a ProcessId back-reference.
        assertTrue(edmXml.contains("name=\"ProcessId\"") && edmXml.contains("dataName=\"ORDER_PROCESS_ID\""),
                "an entity a process starts on create should get a ProcessId back-reference property");
        assertTrue(edmXml.contains("isReadOnlyProperty=\"true\""),
                "system fields (ProcessId, audit columns) should be flagged read-only so forms render them in the read-only details block");

        assertTrue(edmXml.contains("generateDefaultRoles=\"true\""),
                "entities should carry generateDefaultRoles=\"true\" so the REST template enforces access control");
        // The intent grants `Sales` can [Customer:read, Order:create], so Order and Customer are gated
        // by the AUTHORED roles - the gate the controller checks is the role the author declared
        // (#6760). The convention names are neither the gate nor declared for a covered entity.
        assertTrue(edmXml.contains("roleRead=\"Sales\"") && edmXml.contains("roleWrite=\"Sales\""),
                "an entity a permissions can: token names must be gated by the authored role");
        assertFalse(edmXml.contains("OrderFullAccess"), "a covered entity must not fall back to the convention gate no grant mentions");
        // Country is named by no token, so it keeps the convention gates - and its own domain
        // perspective, like the codbex convention.
        assertTrue(edmXml.contains(".Country.CountryReadOnly\""),
                "an entity no can: token names must keep the convention roleRead (<project>.<perspective>.<Entity>ReadOnly)");
        assertTrue(edmXml.contains(".Country.CountryFullAccess\""),
                "an entity no can: token names must keep the convention roleWrite (<project>.<perspective>.<Entity>FullAccess)");
        assertFalse(edmXml.contains(".Settings.CountryReadOnly\""), "a setting entity's role must NOT use the Settings shell perspective");

        // The EDM editor renders the canvas ONLY from mxGraphModel - without it the editor opens
        // empty. Assert the diagram block, an entity vertex, and a relation edge are present.
        assertTrue(edmXml.contains("<mxGraphModel>"), "EDM must carry an mxGraphModel diagram or the editor renders an empty canvas");
        assertTrue(edmXml.contains("style=\"entity\""), "mxGraphModel must contain entity vertices");
        assertTrue(edmXml.contains("<Entity") && edmXml.contains("type=\"Entity\""),
                "mxGraphModel entity cells must carry an Entity value");
        assertTrue(edmXml.contains("edge=\"1\""), "mxGraphModel must wire the foreign-key relations as edges");

        assertTrue(resource("orders.model").exists(), "orders.model should be generated");
        String modelBody = contentOf("orders.model");
        assertTrue(modelBody.contains("\"entities\""), "model JSON should have an entities array");
        assertTrue(modelBody.contains("\"generateDefaultRoles\": \"true\"") && modelBody.contains("CountryFullAccess"),
                "the .model JSON (which drives generation) must carry generateDefaultRoles + the role names");
        assertTrue(modelBody.contains("\"roleWrite\": \"Sales\""),
                "the .model JSON must carry the authored gate for an entity a permissions can: token names");
        assertTrue(modelBody.contains("\"perspectives\""), "model JSON should carry the perspectives array like editor-written files");
        assertTrue(modelBody.contains("\"navigations\""), "model JSON should carry the navigations array like editor-written files");
        // Process glue (triggers, resolvers) is NOT in the EDM model - it lives in the .glue file.
        assertFalse(modelBody.contains("\"triggers\""),
                "the EDM model must not carry process-glue metadata - that lives in the .glue file");
        // Country is declared `kind: setting`, so it is emitted as a SETTING entity (the template engine
        // routes it under the dashboard's Settings menu) instead of a top-level PRIMARY entity.
        assertTrue(modelBody.contains("\"type\": \"SETTING\""), "a setting entity should be emitted with type SETTING");
        assertTrue(edmXml.contains("entityType=\"SETTING\""), "the EDM mxGraph cell should mark the setting entity");
        // A relation that targets a setting entity points its dropdown at the global Settings perspective.
        assertTrue(modelBody.contains("\"relationshipEntityPerspectiveName\": \"Settings\""),
                "a relation targeting a setting entity should resolve to the Settings perspective");

        // Depends-On: Order.Country reacts to Order.Customer (valueFrom the customer's Country FK,
        // filterBy defaulting to the target's PK), and the creditSnapshot scalar auto-populates from
        // the customer's creditLimit (no filterBy on a scalar).
        assertTrue(edmXml.contains("widgetDependsOnProperty=\"Customer\""), "a dependsOn dependent should carry the trigger property name");
        assertTrue(edmXml.contains("widgetDependsOnEntity=\"Customer\""), "a dependsOn dependent should carry the trigger's target entity");
        assertTrue(edmXml.contains("widgetDependsOnValueFrom=\"Country\""),
                "the cascade should read the customer's Country FK (PascalCased from valueFrom: country)");
        assertTrue(edmXml.contains("widgetDependsOnFilterBy=\"Id\""), "filterBy should default to the dependent's own target primary key");
        assertTrue(edmXml.contains("widgetDependsOnValueFrom=\"CreditLimit\""),
                "the scalar auto-populate should read the customer's creditLimit");
        // Header-mediated trigger (#6358): OrderItem.creditSnapshot is triggered by the DOCUMENT's
        // customer, so the trigger resolves on Order and the item carries the header markers.
        assertTrue(edmXml.contains("widgetDependsOnHeader=\"true\""), "a header-mediated dependent should be flagged as header-triggered");
        assertTrue(edmXml.contains("widgetDependsOnHeaderEntity=\"Order\""),
                "a header-mediated dependent should name the document header entity");
        assertTrue(
                modelBody.contains("\"widgetDependsOnProperty\": \"Customer\"")
                        && modelBody.contains("\"widgetDependsOnValueFrom\": \"CreditLimit\""),
                "the .model JSON twin should carry the widgetDependsOn* attributes");

        // Multilingual: Country carries the EDM multilingual attribute (its translations live in
        // ORDERS_COUNTRY_LANG) and the intent's data languages land on the .model root.
        assertTrue(edmXml.contains("multilingual=\"true\""), "a multilingual entity should carry the EDM multilingual attribute");
        assertTrue(modelBody.contains("\"multilingual\": \"true\""), "the .model twin should carry the multilingual attribute");
        assertTrue(modelBody.contains("\"languages\"") && modelBody.contains("\"bg\""),
                "the intent's languages should land on the .model root");
    }

    private void assertGlue() {
        assertTrue(resource("orders.glue").exists(), "the .glue file should be generated");
        String glue = contentOf("orders.glue");
        // Triggers: one per onCreate process trigger.
        assertTrue(
                glue.contains("\"triggers\"") && glue.contains("\"process\": \"OrderApproval\"") && glue.contains("\"entity\": \"Order\""),
                "glue should carry the trigger for the OrderApproval process on Order");
        // Resolvers: one per relation.field referenced in a decision OR a user-task form.
        assertTrue(glue.contains("\"resolvers\"") && glue.contains("\"handler\": \"ResolveOrderCustomerCreditLimit\""),
                "glue should carry the customer.creditLimit resolver (used by both the form and the decision)");
        assertTrue(glue.contains("\"handler\": \"ResolveOrderCustomerName\"") && glue.contains("\"variable\": \"customer_name\""),
                "glue should carry the form-only customer.name resolver");
        // Assignees: one per user task whose assignee is a relation walk.
        assertTrue(
                glue.contains("\"assignees\"") && glue.contains("\"handler\": \"ResolveOrderApprovalCfoReviewAssignee\"")
                        && glue.contains("\"path\": \"salesRep.manager\"") && glue.contains("\"identityProperty\": \"Email\""),
                "glue should carry the cfoReview assignee walk down to the identity property it ends at");
        assertTrue(
                glue.contains("\"fkProperty\": \"Customer\"") && glue.contains("\"targetEntity\": \"Customer\"")
                        && glue.contains("\"targetField\": \"CreditLimit\"") && glue.contains("\"variable\": \"customer_creditLimit\""),
                "the resolver should carry the FK property, target entity/field and the resolved variable");
        // Notifications: one per declarative notification, carrying the rendered Java expressions.
        assertTrue(
                glue.contains("\"notifications\"") && glue.contains("\"name\": \"orderUpdated\"")
                        && glue.contains("\"topicSuffix\": \"-updated\""),
                "glue should carry the orderUpdated notification bound to the -updated topic");
        assertTrue(glue.contains("\"toExpression\": \"\\\"ops@example.com\\\"\""),
                "glue should carry the notification recipient as a Java string expression");
        // Schedules: one per declarative schedule, carrying the cron + the typed query CLAUSES.
        assertTrue(
                glue.contains("\"schedules\"") && glue.contains("\"name\": \"staleOrders\"") && glue.contains("\"cron\": \"0 0 9 * * ?\""),
                "glue should carry the staleOrders schedule with its cron");
        // Issue #7406: the tick's filter is DATA here - the operator, the property and the reading of
        // the value, the relative moment included - and the `Criteria` builder call is rendered from it
        // by the template layer. The glue is the process description every template reads, Java and
        // JavaScript alike; a builder call in it is a runtime package and a Java date API nothing but a
        // Java template can interpret.
        assertTrue(
                glue.contains("\"criteria\"") && glue.contains("\"op\": \"lt\"") && glue.contains("\"property\": \"OrderDate\"")
                        && glue.contains("\"kind\": \"moment\"") && glue.contains("\"shape\": \"date\"")
                        && glue.contains("\"offset\": \"P7D\"") && glue.contains("\"forward\": false"),
                "glue should carry the schedule's query as typed clauses, the relative moment included");
        assertFalse(glue.contains("Criteria.create()"), "no builder call belongs in the glue: " + glue);
        // Issue #7425: nor does any EXPRESSION - a mapped value, a row or event guard, a print
        // language or file name, a timer's due moment - travel as readings ({kind, ...}) the template
        // layer renders, so none of the keys that used to carry the rendered Java exists any more.
        for (String rendered : List.of("expr", "guard", "guardExpr", "guardExpression", "attachLanguageExpression",
                "attachFileNameExpression", "languageExpression", "fileNameExpression", "dueExpression", "conditionalRuleGuards")) {
            assertFalse(glue.contains("\"" + rendered + "\": "), "the glue must not carry the rendered [" + rendered + "]: " + glue);
        }
        assertFalse(glue.contains("Calc.eval"), "no Calc evaluation belongs in the glue: " + glue);
        assertTrue(glue.contains("\"guardTerms\""), "glue should carry every event guard as neutral terms");
        assertTrue(glue.contains("\"language\": {") && glue.contains("\"kind\": \"languageFrom\""),
                "glue should carry the snapshot's languageFrom render language as a reading");
        // Integrations: one per outbound integration, carrying the HTTP method + URL expression.
        assertTrue(glue.contains("\"integrations\"") && glue.contains("\"name\": \"pushOrderToWarehouse\"")
                && glue.contains("\"clientMethod\": \"post\""), "glue should carry the pushOrderToWarehouse integration as a POST");
        assertTrue(glue.contains("Configurations.get(\\\"WAREHOUSE_URL\\\")"),
                "glue should carry the integration URL as a config lookup expression");
        assertTrue(
                glue.contains("\"name\": \"announceOrder\"") && glue.contains("\"hasPayload\": true")
                        && glue.contains("\"key\": \"messageId\""),
                "glue should carry the declared payload of the announceOrder integration");
        // Inbound: one per webhook, carrying the path + the entity to create.
        assertTrue(glue.contains("\"inbound\"") && glue.contains("\"name\": \"ingestOrder\"") && glue.contains("\"path\": \"/ingest\""),
                "glue should carry the ingestOrder inbound webhook with its path");
        // Rollups: the two recompute listeners for the customerOrderCount counter.
        assertTrue(glue.contains("\"rollups\"") && glue.contains("\"className\": \"OrderCustomerRollupOnCreate\"")
                && glue.contains("\"countField\": \"OrderCount\""), "glue should carry the customerOrderCount rollup listeners");
    }

    private void assertAppTestManifest() {
        assertTrue(resource("orders.test").exists(), "the .test app-test manifest should be generated");
        String manifest = contentOf("orders.test");
        // module-level coordinates: module id + the sanitized REST base + standalone shell + id property
        assertTrue(manifest.contains("\"module\": \"orders\""), "the manifest names the module");
        assertTrue(manifest.contains("\"restBase\": \"/services/java/" + PROJECT + "/gen/orders/api\""),
                "the manifest carries the sanitized REST base");
        assertTrue(manifest.contains("\"standaloneShell\": \"/services/web/" + PROJECT + "/gen/orders/index.html\""),
                "the manifest carries the standalone shell URL");
        assertTrue(manifest.contains("\"idProperty\": \"Id\""), "the manifest carries the id property");
        // the document master renders as a document layout; the composition detail child is excluded
        assertTrue(manifest.contains("\"name\": \"Order\"") && manifest.contains("\"layout\": \"document\""),
                "the Order document master should be a document layout");
        assertFalse(manifest.contains("\"name\": \"OrderItem\""), "the composition detail child should be excluded");
        // a plain entity is a manage-list with its controller + route
        assertTrue(manifest.contains("\"name\": \"Customer\"") && manifest.contains("CustomerController")
                && manifest.contains("\"#/Customer\""), "the Customer entity should carry its controller api and route");
        // the multilingual setting entity is flagged
        assertTrue(manifest.contains("\"name\": \"Country\"") && manifest.contains("\"multilingual\": true"),
                "the multilingual Country entity should be flagged");
        // The two attributes read back off the generated .model rather than re-derived (#7411): the
        // input-format guard a `format: email` / `pattern:` field carries, so the runner's sample
        // value has that shape instead of being refused with 400. (The same read-back carries
        // `isReadOnlyProperty`, which keeps a platform-owned `number:` field out of the runner's
        // hands.) A numeric property's widgetPattern is a display format and must NOT travel.
        assertTrue(manifest.contains("\"pattern\": \"^[^@\\\\s]+@[^@\\\\s]+\\\\.[A-Za-z]{2,}$\""),
                "the SalesRep email field should carry its input-format regex");
        assertFalse(manifest.contains("### ###"), "a numeric display format is not an input guard and must not be emitted");
        // Order.Country copies the chosen customer's country, which narrows its picker to that one row:
        // without the valueFrom the runner sampled the first Country and the walk timed out (#7957)
        assertTrue(manifest.replaceAll("\\s", "")
                           .contains("\"dependsOn\":{\"relation\":\"Customer\",\"valueFrom\":\"Country\"}"),
                "the Order.Country relation should carry the valueFrom it copies off its Customer: " + manifest);
    }

    /**
     * Every code generation of the project keeps its own {@code .gen} descriptor (#7057).
     *
     * <p>
     * This project is the reproducer's shape: its model and its glue are {@code orders.model} and
     * {@code orders.glue}, two model files of one project differing only in extension, and one Generate
     * runs a code generation against each. Named after the base name alone, both descriptors were
     * written to {@code orders.gen} and the survivor described only the generation that ran last - the
     * model generation's parameters, the whole perspectives/entities tree, were simply gone from the
     * record a regeneration reads.
     */
    private void assertGenerationDescriptors() {
        assertTrue(resource("orders.model.gen").exists(), "the model generation should keep its own descriptor");
        assertTrue(resource("orders.glue.gen").exists(), "the glue generation should keep its own descriptor");
        assertTrue(contentOf("orders.model.gen").contains("template-application-ui-harmonia-java"),
                "the model descriptor should record the full-stack template it was generated with");
        assertTrue(contentOf("orders.model.gen").contains("\"perspectives\""),
                "the model descriptor should carry the parameter graph a regeneration replays");
        assertTrue(contentOf("orders.glue.gen").contains("template-application-events-java"),
                "the glue descriptor should record the glue template it was generated with");
    }

    private void assertSettings() {
        assertTrue(resource("orders.settings").exists(), "the .settings file should be scaffolded");
        String settings = contentOf("orders.settings");
        assertTrue(settings.contains("\"generation\"") && settings.contains("template-application-ui-harmonia-java"),
                "settings should carry the model generation recipe");
        assertTrue(settings.contains("\"glue\"") && settings.contains("template-application-events-java"),
                "settings should carry the glue generation recipe");
        assertTrue(
                settings.contains("\"overrides\"") && settings.contains("\"OrderApproval\"")
                        && settings.contains("\"ResolveOrderCustomerCreditLimit\"") && settings.contains("\"ApproveOrder\""),
                "settings should enumerate the trigger / resolver / form overrides");
        assertTrue(settings.contains("\"candidateGroupsExtra\"") && settings.contains("ADMINISTRATOR"),
                "settings should default candidateGroupsExtra to ADMINISTRATOR");
    }

    @Test
    void task_form_renders_its_labels_through_the_module_catalog() {
        // A BPM task form is a standalone page (no SPA shell), which is why its content used to render
        // in English while the shell pages around it were translated: it never loaded the translator and
        // baked every label in as a literal. The catalog it needs is the one this same generation emits.
        String yaml = """
                name: invoices
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 50 }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, required: true, length: 20 }
                      - { name: total, type: decimal }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                processes:
                  - name: InvoiceApproval
                    trigger: { onCreate: Invoice }
                    steps:
                      - { name: approve, kind: userTask, args: { assignee: manager, form: ApproveInvoice } }
                      - { name: decide, kind: decision, args: { if: "action == 'approve'", then: activate, else: cancel } }
                      - { name: activate, kind: serviceTask, args: { setRelationField: Status, value: 2, next: done } }
                      - { name: cancel, kind: serviceTask, args: { setRelationField: Status, value: 3, next: end } }
                      - { name: done, kind: end }
                forms:
                  - name: ApproveInvoice
                    forEntity: Invoice
                    fields: [number, total]
                    actions: [approve, reject]
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: APPROVED }
                      - { id: 3, name: CANCELLED }
                """;
        writeIntent(yaml);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        generateFromModel("template-form-builder-harmonia/template/template.js", "ApproveInvoice.form");

        // The catalog the translate action emits, keyed by the form's own prefix: every label is in it.
        String catalog = contentOf("i18n/en-US/ApproveInvoice.form.json");
        assertTrue(catalog.contains("\"ApproveInvoice-form\""), "the catalog should be keyed by the form translation prefix");
        // A field's label is keyed by the field's control id, so renaming it keeps its translation (#8786);
        // a button and a status step stay keyed by their text.
        assertTrue(catalog.contains("\"NumberId\": \"Number\"") && catalog.contains("\"TotalId\": \"Total\""),
                "the field labels should land in the catalog under their control ids, got: " + catalog);
        assertTrue(catalog.contains("\"Approve\": \"Approve\"") && catalog.contains("\"Reject\": \"Reject\""),
                "the action button captions should land in the catalog, got: " + catalog);
        assertTrue(catalog.contains("\"DRAFT\": \"DRAFT\"") && catalog.contains("\"APPROVED\": \"APPROVED\""),
                "the status step labels should land in the catalog, got: " + catalog);

        // ... and the generated page consumes it: the translator is loaded with this project's namespace
        // bootstrapped (the page has no window.App to read it from), and every label binds through T()
        // with the English literal as the fallback.
        String index = contentOf("gen/ApproveInvoice/forms/ApproveInvoice/index.html");
        assertTrue(index.contains("/services/web/application-core/shell/js/services/i18n.js"),
                "the standalone form must load the shared translator");
        assertTrue(index.contains("App.config.projectName = '" + PROJECT + "'"),
                "the form must bootstrap its catalog namespace - i18n.js reads it at load");
        String prefix = "T('" + PROJECT + ":ApproveInvoice-form.t.";
        assertTrue(index.contains("tracking-tight\" x-text=\"" + prefix), "the form title should resolve through the catalog");
        assertTrue(index.contains("x-text=\"" + prefix + "NumberId', 'Number')\""), "a field label should resolve through the catalog");
        assertTrue(index.contains("x-text=\"" + prefix + "Approve', 'Approve')\""),
                "an action button caption should resolve through the catalog");
        // A step is matched on its seed id - the record's status holds the id, its name is a variable of
        // its own (#8912) - and the displayed `title` is the translated name.
        assertTrue(index.contains("title: " + prefix + "DRAFT', 'DRAFT')"), "a status step should carry its translated title");
        assertTrue(index.contains("{ id: '1', label: 'DRAFT'"), "a status step should carry its seed id");
        assertTrue(index.contains("findIndex(s => s.id === String(model.Status))"), "the active step should be matched on the status id");
        assertTrue(index.contains("x-text=\"step.title\""), "the step indicator should render the translated title");

        String formJs = contentOf("gen/ApproveInvoice/forms/ApproveInvoice/form.js");
        assertTrue(formJs.contains("T('" + PROJECT + ":ApproveInvoice-form.messages.submitted'"),
                "the submit outcome messages should resolve through the catalog");
    }

    @Test
    void settings_overrides_skip_generation_and_are_preserved() {
        writeIntent(INTENT_YAML);
        // First Generate scaffolds orders.settings (everything generate:true) and emits the form.
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        assertTrue(resource("ApproveOrder.form").exists());

        // The developer opts out of the form and the trigger (uses hand-written ones).
        writeProjectFile("orders.settings", """
                {
                  "overrides": {
                    "forms":    { "ApproveOrder":  { "generate": false } },
                    "triggers": { "OrderApproval": { "generate": false } }
                  }
                }
                """);

        // Regenerate: the opted-out form is no longer emitted (and is scrubbed); the glue has no trigger.
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("written", not(hasItem("ApproveOrder.form")))
                                                 .body("scrubbed", hasItem("ApproveOrder.form")));
        assertFalse(resource("ApproveOrder.form").exists(), "an opted-out form must not be generated");
        String glue = contentOf("orders.glue");
        // businessKeyProperty is emitted ONLY by a trigger entry, so its absence means the opted-out
        // trigger was not generated. (This used to key on "keyProperty", which other glue blocks may
        // legitimately need too - a notify's attach: print carries its own PK reference - so the proxy
        // now names a genuinely trigger-only key.)
        assertFalse(glue.contains("\"businessKeyProperty\""), "an opted-out trigger must not appear in the glue (no trigger entries)");
        // The resolver was not opted out, so it survives.
        assertTrue(glue.contains("\"handler\": \"ResolveOrderCustomerCreditLimit\""), "a non-opted-out resolver should still be generated");
        // The developer's settings file is preserved verbatim, not overwritten by the scaffold.
        assertTrue(contentOf("orders.settings").contains("\"generate\": false"),
                "the edited settings must be preserved across regeneration");
    }

    /**
     * The URL-shaped half of the access model. The generated app's web surface had no gate at all -
     * nothing emitted an {@code .access} - and a hand-authored one at the project root is scrub-owned,
     * so it survived only under {@code custom/}, which was documented nowhere. Generate now derives the
     * constraints for the paths the templates publish from the same {@code can:} tokens, opt-in through
     * the project's {@code .settings} because the paths belong to the stack its recipes name (#6760).
     */
    @Test
    void access_constraints_are_generated_from_the_can_tokens_when_the_settings_ask() {
        writeIntent(INTENT_YAML);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));
        assertFalse(resource("orders.access").exists(), "the access artefact must not appear until the settings ask for it");

        writeProjectFile("orders.settings", """
                {
                  "access": { "generate": true }
                }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("written", hasItem("orders.access")));
        String access = contentOf("orders.access");
        // Order is gated by `Sales` (can: [Order:create]); the constraint covers the controller
        // subtree and the generated pages, with method * - the read/write split stays in the
        // controller, which reads through POST .../search.
        assertTrue(access.contains("/services/java/" + PROJECT + "/gen/orders/api/order/OrderController/**"), access);
        assertTrue(access.contains("/services/web/" + PROJECT + "/gen/orders/views/Order/Order-*.html"), access);
        assertTrue(access.contains("\"method\": \"*\""), access);
        assertTrue(access.contains("\"Sales\""), access);
        // Country is named by no token, so it keeps the convention gates and gets no constraint.
        assertFalse(access.contains("CountryController"), access);

        // Turning it back off scrubs the artefact - .access is intent-owned, which is exactly why a
        // hand-authored one at the project root cannot live here.
        writeProjectFile("orders.settings", """
                {
                  "access": { "generate": false }
                }
                """);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("scrubbed", hasItem("orders.access")));
        assertFalse(resource("orders.access").exists(), "a no-longer-generated access artefact must be scrubbed");
    }

    private void assertBpmn() {
        String body = contentOf("OrderApproval.bpmn");
        // The process keeps its compact id but gets a human-readable name; tasks likewise.
        assertTrue(body.contains("<process id=\"OrderApproval\" name=\"Order Approval\""),
                "the process should keep its id but carry a humanized name");
        assertTrue(body.contains("<userTask id=\"managerReview\" name=\"Manager Review\""),
                "BPMN should map managerReview to a userTask with a humanized name");
        // The process declares where its display names are translated. The Inbox, the notification
        // bell and the task-form dialog are shared by every deployed app, so this is the only way a
        // task can be named in the user's language there: the inbox serves each task the key of its
        // entry (this catalog + the task's BPMN id, which is the authored step name).
        assertTrue(body.contains("<flowable:property name=\"taskLabelCatalog\" value=\"intent-test:orders-model.processes\">"),
                "the process should declare its module's label catalog, got: " + body);
        // The assignee "manager" resolves to the declared role "Manager" (case-insensitive); the
        // settings' candidateGroupsExtra (ADMINISTRATOR by default) is appended so an admin can claim.
        assertTrue(body.contains("flowable:candidateGroups=\"Manager,ADMINISTRATOR\""),
                "the userTask candidateGroups must be the resolved role plus the settings' extra groups");
        assertFalse(body.contains("flowable:candidateGroups=\"manager\""), "the candidate group must not keep the raw lower-case assignee");
        // The form key must be the served form-page URL so the Inbox "Open Form" navigates to the page
        // (a bare name resolves relative to the inbox and 404s).
        assertTrue(body.contains("flowable:formKey=\"/services/web/intent-test/gen/ApproveOrder/forms/ApproveOrder/index.html\""),
                "the userTask formKey must be the generated form page URL");
        assertTrue(body.contains("<exclusiveGateway id=\"bigOrder\" name=\"Big Order\""),
                "BPMN should map the decision step to an exclusiveGateway with a humanized name");
        // A service task with no `call` binds to a generated Java handler under custom/.
        assertTrue(
                body.contains("<serviceTask id=\"notifyCustomer\" name=\"Notify Customer\"")
                        && body.contains("<![CDATA[custom.NotifyCustomer]]>"),
                "a no-call service task should bind to ${JavaTask} -> custom.<Step>");
        // A flow into a step lands on the FIRST node it expands to - here the assignee-walk delegate
        // that publishes the login cfoReview's flowable:assignee reads. Jumping straight at the task
        // would sail past it and the expression would fail task creation outright.
        assertTrue(body.contains("id=\"flow_bigOrder_then\" sourceRef=\"bigOrder\" targetRef=\"resolveOrderApprovalCfoReviewAssignee\""),
                "the conditioned flow should target the `then` step, entering at its resolver");
        assertTrue(body.contains("sourceRef=\"resolveOrderApprovalCfoReviewAssignee\" targetRef=\"cfoReview\""),
                "the assignee resolver should run right before the task it routes");
        assertTrue(body.contains("gen.events.orders.ResolveOrderApprovalCfoReviewAssignee"),
                "the assignee resolver task should point at its generated handler FQN");
        assertTrue(body.contains("flowable:assignee=\"${__assignee_cfoReview}\""),
                "the task should bind its assignee to the variable the resolver publishes");
        assertTrue(body.contains("flowable:candidateGroups=\"Cfo,ADMINISTRATOR\""),
                "an assignee walk keeps its fallback candidate group, so an unresolved walk still leaves a claimable task");
        assertTrue(body.contains("id=\"flow_bigOrder_default\" sourceRef=\"bigOrder\" targetRef=\"notifyCustomer\""),
                "the gateway default flow should target the `else` step so small orders skip CFO review");
        // customer.creditLimit is referenced by BOTH the managerReview user-task form and the bigOrder
        // decision; customer.name only by the form. Each relation.field gets a JavaTask resolver inserted
        // before the EARLIEST step that needs it - here the managerReview form - so the form fields are
        // populated and the later decision still tests the (process-global, already-resolved) variable.
        // The resolver task id is the lower-camel form of the handler (unified with the authored step
        // ids), with a humanized name; the delegate still resolves the PascalCase handler class.
        assertTrue(
                body.contains("<serviceTask id=\"resolveOrderCustomerCreditLimit\" name=\"Resolve Order Customer Credit Limit\"")
                        && body.contains("flowable:delegateExpression=\"${JavaTask}\""),
                "a JavaTask resolver service task should be generated for the shared relation.field");
        assertTrue(
                body.contains("gen.events.orders.ResolveOrderCustomerCreditLimit")
                        && body.contains("gen.events.orders.ResolveOrderCustomerName"),
                "both the shared and the form-only relation.field should produce a resolver task pointing at its handler FQN");
        assertTrue(
                body.contains("sourceRef=\"start\" targetRef=\"resolveOrderCustomerCreditLimit\"")
                        && body.contains("sourceRef=\"resolveOrderCustomerName\" targetRef=\"managerReview\""),
                "the resolvers should sit at the head of the flow, right before the user-task form that needs them");
        assertTrue(body.contains("sourceRef=\"managerReview\" targetRef=\"bigOrder\""),
                "the decision should follow the form directly - its resolver already ran before the form, not just before the gateway");
        assertTrue(body.contains("${customer_creditLimit > 10000}"),
                "the decision condition should be rewritten to test the resolved variable");
        assertFalse(body.contains("customer.creditLimit"), "the raw relation.field path must not leak into the BPMN condition");

        // The Flowable/Oryx modeler renders the canvas ONLY from the diagram interchange - without it
        // the editor opens empty. Assert the diagram block, a node shape, and a flow edge are present.
        assertTrue(body.contains("<bpmndi:BPMNDiagram"), "BPMN must carry a bpmndi diagram or the editor renders an empty canvas");
        assertTrue(body.contains("<bpmndi:BPMNShape bpmnElement=\"managerReview\""), "the diagram must place a shape for each node");
        assertTrue(body.contains("<bpmndi:BPMNEdge bpmnElement=\"flow_bigOrder_then\""), "the diagram must draw an edge for each flow");
        assertTrue(body.contains("<omgdc:Bounds"), "shapes must carry layout bounds");
    }

    private void assertForm() {
        String body = contentOf("ApproveOrder.form");
        assertTrue(body.contains("\"controlId\": \"header\""), "form should start with a header control");
        assertTrue(body.contains("\"controlId\": \"input-date\""), "form should pick input-date for the orderDate field");
        assertTrue(body.contains("\"controlId\": \"input-number\""), "form should pick input-number for the total decimal field");
        assertTrue(body.contains("\"model\": \"OrderDate\""),
                "form field model should bind to the PascalCase entity property (orderDate -> OrderDate)");
        // A relation.field form field (customer.creditLimit / customer.name) binds to the resolver-set
        // process variable (<relation>_<field>, NOT a PascalCase property), is typed from the TARGET
        // entity's field (creditLimit is decimal -> input-number), is read-only, and is labelled by the
        // humanized path. The matching resolver step is asserted in assertBpmn / the glue test.
        assertTrue(body.contains("\"model\": \"customer_creditLimit\""),
                "a relation.field control should bind to the resolver-set process variable, not a PascalCase property");
        assertTrue(body.contains("\"model\": \"customer_name\""), "a form-only relation.field should also bind to its resolver variable");
        assertTrue(body.contains("\"label\": \"Customer Credit Limit\""), "a relation.field label should be the humanized path");
        assertTrue(body.contains("\"readonly\": true"),
                "a relation.field control should be read-only (resolved related data, not editable)");
        assertTrue(body.contains("\"type\": \"positive\""), "form should mark the approve button as positive");
        assertTrue(body.contains("onApproveClicked"), "form code should declare the approve handler");
        // The action handler must complete the BPM task, not be a no-op stub. (The .form code is
        // HTML-escaped by Gson - ' becomes \\u0027, = becomes \\u003d - so match escape-free substrings;
        // the form-builder un-escapes the code when it injects it into the controller.)
        assertTrue(body.contains("__completeTask("), "the action buttons should complete the task");
        assertTrue(body.contains("/services/inbox/tasks/") && body.contains("COMPLETE"),
                "the form should complete the task via the per-task permission-checked Inbox endpoint");
        assertFalse(body.contains("/services/bpm/bpm-processes/tasks/"),
                "the form must not use the role-guarded BPM endpoint, which would block candidate-group users");
        assertTrue(body.contains("closeWindow(") && body.contains("window.close("),
                "on completion the form should close its host (dialog via closeWindow, standalone via window.close)");
        assertFalse(body.contains("TODO: wire"), "the action handlers must no longer be TODO stubs");
        // The clicked button's action MUST win over a stale `action` in the model (a prior task in a
        // multi-step flow set it as a process variable, preloaded on open): the completion payload
        // strips `action` + control vars (__*) from the model and sets `action` LAST. Without this,
        // an Approve completes down the reject branch (the approve-as-reject bug). The .form code is
        // Gson-escaped (' -> \\u0027), so match escape-free substrings.
        assertTrue(body.contains("__data.action") && body.contains(".indexOf(") && body.contains("__data"),
                "the completion payload must be rebuilt with the button action winning, not Object.assign with the model last");
        assertFalse(body.contains("Object.assign({ action: action }, $scope.model"),
                "the buggy merge (stale model action overwrites the button) must be gone");
    }

    private void assertReport() {
        String body = contentOf("OrdersByCustomer.report");
        assertTrue(body.contains("\"name\": \"OrdersByCustomer\""), "report should carry its declared name");
        // Order is a reserved word, so the base alias carries the #8234 suffix - the same alias the query
        // uses.
        assertTrue(body.contains("\"alias\": \"Order_\""), "report alias should be the source entity, suffixed off the keyword list");
        assertTrue(body.contains("\"table\": \"ORDERS_ORDER\""),
                "report table should be the same intent-prefixed table name the EDM declares as dataName");
        assertTrue(body.contains("\"aggregate\": \"COUNT\""), "count(*) should be parsed into an aggregate COUNT column");

        // month(field) buckets the date dimension into a sortable YYYYMM integer, grouped the same way.
        String monthly = contentOf("OrdersByMonth.report");
        assertTrue(
                monthly.contains(
                        "(EXTRACT(YEAR FROM Order_.\\\"ORDER_ORDER_DATE\\\") * 100 + EXTRACT(MONTH FROM Order_.\\\"ORDER_ORDER_DATE\\\"))"),
                "a month(field) dimension should emit the YYYYMM EXTRACT expression");
        assertTrue(monthly.contains("as \\\"Month Order Date\\\""), "the bucketed column should carry a humanized alias");
        assertTrue(monthly.contains("GROUP BY (EXTRACT(YEAR"), "the aggregation should group by the bucket expression");

        // Rendering metadata on the model: numeric columns right-align, decimals carry the money pattern.
        assertTrue(body.contains("\"align\": \"right\""), "numeric report columns should carry align: right");
        assertTrue(body.contains("\"pattern\": \"### ### ### ##0.00\""), "decimal report columns should carry the money pattern");
        assertTrue(body.contains("\"aggregate\": \"SUM\""), "sum(total) should be parsed into an aggregate SUM column");
        // The query is materialised SQL (not left empty): SELECT ... FROM <table> as <alias> ... GROUP BY.
        // Physical table/column identifiers are double-quoted so the SQL runs on PostgreSQL (which folds
        // unquoted identifiers to lower case); aliases stay unquoted.
        // The quotes are escaped (\") inside the JSON .report file's query string, so match that form.
        assertTrue(body.contains("SELECT ") && body.contains("FROM \\\"ORDERS_ORDER\\\" as Order_") && body.contains("GROUP BY"),
                "report query should be a materialised SQL statement with GROUP BY, not empty");
        assertTrue(body.contains("SUM(Order_.\\\"ORDER_TOTAL\\\")"),
                "sum(total) should aggregate the quoted, qualified ORDER_TOTAL column");
        assertTrue(body.contains("\"roleRead\":"), "report should carry default-role read security");
        // A bare to-one relation dimension (customer) joins the related table and shows its name field,
        // grouping by the name - not the raw FK id. The relation is optional, so the join is LEFT: an
        // order without a customer stays in the report with the dimension empty (dirigible #7105).
        assertTrue(
                body.contains(
                        "LEFT JOIN \\\"ORDERS_CUSTOMER\\\" as Customer ON Order_.\\\"ORDER_CUSTOMER\\\" = Customer.\\\"CUSTOMER_ID\\\""),
                "a bare optional relation dimension (customer) should LEFT JOIN the related entity with quoted identifiers");
        assertTrue(body.contains("SELECT Customer.\\\"CUSTOMER_NAME\\\" as") && body.contains("GROUP BY Customer.\\\"CUSTOMER_NAME\\\""),
                "the bare relation dimension should select + group by the related entity's name, not its FK id");
        // The query is not the only place the structure lives: the report editor's visual builder
        // rebuilds the query from the model on open, so a join present only in the query string was
        // deleted the moment the file was saved (dirigible #6675). Same for a computed dimension,
        // which degraded to its raw column, and for an empty conditions array, which emitted a bare
        // WHERE. The builder-owned model has to say exactly what the query says.
        assertTrue(body.contains("\"joins\": ["), "the resolved joins should be part of the model the report editor edits");
        assertTrue(
                body.contains("\"name\": \"ORDERS_CUSTOMER\"") && body.contains("\"type\": \"LEFT\"")
                        && body.contains("\"condition\": \"Order_.\\\"ORDER_CUSTOMER\\\" = Customer.\\\"CUSTOMER_ID\\\"\""),
                "a join row should carry the physical table, the join type and the ON condition");
        assertTrue(monthly.contains(
                "\"expression\": \"(EXTRACT(YEAR FROM Order_.\\\"ORDER_ORDER_DATE\\\") * 100 + EXTRACT(MONTH FROM Order_.\\\"ORDER_ORDER_DATE\\\"))\""),
                "a computed dimension should carry its expression on the column, else it degrades to the raw column on save");
        assertFalse(body.contains("\"conditions\""),
                "an unfiltered report should emit no conditions at all - an empty array makes the editor emit a bare WHERE");

        // A relation.field dimension joins the related table; the filter becomes a qualified WHERE. The
        // order is the line's composition parent - never missing - so that join stays INNER.
        String joined = contentOf("BigOrderItems.report");
        assertTrue(
                joined.contains(
                        "INNER JOIN \\\"ORDERS_ORDER\\\" as Order_ ON OrderItem.\\\"ORDER_ITEM_ORDER\\\" = Order_.\\\"ORDER_ID\\\""),
                "a relation.field dimension over a composition parent (order.orderDate) should INNER JOIN it on its FK");
        assertTrue(joined.contains("WHERE OrderItem.\\\"ORDER_ITEM_QUANTITY\\\" > 1"),
                "the intent filter should become a WHERE with the field rewritten to its quoted, qualified column");
        assertTrue(
                joined.contains("\"left\": \"OrderItem.\\\"ORDER_ITEM_QUANTITY\\\"\"") && joined.contains("\"operation\": \">\"")
                        && joined.contains("\"right\": \"1\""),
                "the filter should also be the builder-owned condition, with the same quoted column the query uses");

        // kind: balance - the six windowed totals around the runtime :fromDate/:toDate parameters,
        // declared on the .report in the editor's {name, type, initial} shape with all-time defaults.
        String balance = contentOf("OrderBalance.report");
        assertTrue(balance.contains("\"kind\": \"balance\""), "the balance report should carry its kind");
        assertTrue(balance.contains(
                "SUM(CASE WHEN Order_.\\\"ORDER_ORDER_DATE\\\" < :fromDate THEN COALESCE(Order_.\\\"ORDER_TOTAL\\\", 0) ELSE 0 END) as \\\"Opening Debit\\\""),
                "the opening debit should sum the debit amount strictly before :fromDate");
        assertTrue(balance.contains(
                "SUM(CASE WHEN Order_.\\\"ORDER_ORDER_DATE\\\" >= :fromDate AND Order_.\\\"ORDER_ORDER_DATE\\\" <= :toDate THEN COALESCE(Order_.\\\"ORDER_CREDIT_SNAPSHOT\\\", 0) ELSE 0 END) as \\\"Credit\\\""),
                "the period credit should sum the credit amount inside the inclusive window");
        assertTrue(balance.contains(
                "SUM(CASE WHEN Order_.\\\"ORDER_ORDER_DATE\\\" <= :toDate THEN COALESCE(Order_.\\\"ORDER_TOTAL\\\", 0) ELSE 0 END) as \\\"Closing Debit\\\""),
                "the closing debit should sum everything up to and including :toDate");

        assertTrue(balance.contains("\"name\": \"fromDate\"") && balance.contains("\"name\": \"toDate\""),
                "the balance report should declare the two window parameters");
        assertTrue(balance.contains("\"initial\": \"1900-01-01\"") && balance.contains("\"initial\": \"9999-12-31\""),
                "the window parameters should default to the all-time balance");
        // correspondence - the counter-side lines of the same document as an extra grouping bucket.
        // The parameter-free structure is a generated .view artifact (#6938): the self-join and the
        // allocation live there, and the .report reads the view as its base table.
        String correspondenceView = contentOf("OrderItemCorrespondenceCorrespondence.view");
        assertTrue(correspondenceView.contains("\"name\": \"ORDERS_ORDER_ITEM_CORRESPONDENCE_CORRESPONDENCE\""),
                "the correspondence structure should be a named database view");
        assertTrue(correspondenceView.contains(
                "LEFT JOIN \\\"ORDERS_ORDER_ITEM\\\" as OrderItemCorrespondent ON OrderItemCorrespondent.\\\"ORDER_ITEM_ORDER\\\" = OrderItem.\\\"ORDER_ITEM_ORDER\\\" AND ((OrderItemCorrespondent.\\\"ORDER_ITEM_ID\\\" <> OrderItem.\\\"ORDER_ITEM_ID\\\""),
                "the correspondence axis should LEFT self-join the source on the document its lines share, facing the other lines");
        assertTrue(
                correspondenceView.contains(
                        "as OrderCorrespondent ON OrderItemCorrespondent.\\\"ORDER_ITEM_ORDER\\\" = OrderCorrespondent."),
                "the bucket path should be resolved against the counter-side line, under its own alias");
        assertTrue(correspondenceView.contains("as \\\"CORRESPONDENT_ORDER_ORDER_DATE\\\""),
                "the correspondence bucket should be exposed as a plain view column");
        assertTrue(
                correspondenceView.contains("CAST(COALESCE(OrderItem.\\\"ORDER_ITEM_QUANTITY\\\", 0) AS DECIMAL(34,12))")
                        && correspondenceView.contains("NULLIF(DocumentTotals.\\\"TOTAL_CREDIT\\\" - "),
                "each amount should be allocated over the counter-side buckets of its own document, inside the view");
        String correspondence = contentOf("OrderItemCorrespondence.report");
        assertTrue(correspondence.contains("\"table\": \"ORDERS_ORDER_ITEM_CORRESPONDENCE_CORRESPONDENCE\""),
                "the .report should read the generated view as its base table");
        assertTrue(correspondence.contains(
                "SUM(CASE WHEN OrderItem.\\\"ENTRY_DATE\\\" >= :fromDate AND OrderItem.\\\"ENTRY_DATE\\\" <= :toDate THEN OrderItem.\\\"ALLOCATED_DEBIT\\\" ELSE 0 END) as \\\"Debit\\\""),
                "the thin query should window the view's allocated amounts - the named parameters stay on the .report side");
        assertTrue(correspondence.contains("as \\\"Correspondent Order Order Date\\\""),
                "the correspondence bucket should still be a grouping column of the report");
        assertFalse(correspondence.contains("OrderItemCorrespondent"), "the structure must not be re-shipped inside the .report query");

        // kind: statement - the same window, but the rows are the declared lines. The line
        // classification is a generated .view (#6938); the .report keeps the subquery reducing the
        // ledger to a balance per account code and a thin join decoding each view row's measure.
        String statementView = contentOf("OrderStatementLines.view");
        assertTrue(statementView.contains("\"name\": \"ORDERS_ORDER_STATEMENT_LINES\""),
                "the statement's line classification should be a named database view");
        assertTrue(
                statementView.contains("CAST('A.I' AS VARCHAR(255))") && statementView.contains("CAST('Alpine markets' AS VARCHAR(4000))"),
                "each line should carry its code and label in the view");
        assertTrue(statementView.contains("(Country.\\\"COUNTRY_CODE2\\\" = 'AL' OR Country.\\\"COUNTRY_CODE2\\\" = 'AT')"),
                "a comma-separated selector of exact codes should be an OR of equalities over the account nomenclature");
        assertTrue(statementView.contains("SUBSTRING(Country.\\\"COUNTRY_CODE2\\\" FROM 1 FOR 1) >= 'B'"),
                "a range selector should compare equally long code prefixes, not the whole code");
        String statement = contentOf("OrderStatement.report");
        assertTrue(statement.contains("\"kind\": \"statement\""), "the statement report should carry its kind");
        assertTrue(statement.contains("WITH \\\"ACCOUNT_BALANCES\\\" as (") && statement.contains("GROUP BY Country.\\\"COUNTRY_CODE2\\\""),
                "the statement should reduce the ledger to one balance per account code before its lines read it");
        assertTrue(statement.contains("FROM \\\"ORDERS_ORDER_STATEMENT_LINES\\\" as \\\"STATEMENT_LINES\\\""),
                "the thin query should read the generated lines view");
        assertFalse(statement.contains("Alpine markets"), "the line labels belong to the view, not the .report query");
        assertTrue(statement.contains("ORDER BY \\\"STATEMENT_LINES\\\".\\\"LINE_ORDINAL\\\""),
                "the statement should render its lines in the authored order");
        assertTrue(statement.contains("\"alias\": \"Code\"") && statement.contains("\"alias\": \"Label\"")
                && statement.contains("\"alias\": \"Amount\""), "a statement's columns are Code / Label / Amount");
        assertTrue(statement.contains("\"name\": \"fromDate\"") && statement.contains("\"name\": \"toDate\""),
                "a statement should declare the same window parameters as a balance report");
    }

    private void assertRoles() {
        String body = contentOf("orders.roles");
        assertTrue(body.contains("\"name\": \"Sales\""), "Sales role should be present");
        assertTrue(body.contains("\"name\": \"Manager\""), "Manager role should be present");
        assertTrue(body.contains("\"description\": \"Sales staff\""), "Role descriptions should be carried through");
    }

    private void assertSeeds() {
        String csvimBody = contentOf("countries.csvim");
        assertTrue(csvimBody.contains("\"table\": \"ORDERS_COUNTRY\""),
                "csvim should target the same intent-prefixed table name the EDM declares as dataName");
        assertTrue(csvimBody.contains("\"file\": \"/" + PROJECT + "/countries.csv\""),
                "csvim file path must be project-qualified - CsvimProcessor resolves it against /registry/public");

        String csvBody = contentOf("countries.csv");
        assertTrue(csvBody.startsWith("COUNTRY_ID,COUNTRY_NAME,COUNTRY_CODE2"),
                "csv header should carry the upper-snake column names in entity-field order");
        assertTrue(csvBody.contains("1,Afghanistan,AF"), "csv should include the Afghanistan row with an integral id");

        // The bg translation seed lands in the language table with the codbex _LANG shape.
        String langCsvim = contentOf("countries-bg.csvim");
        assertTrue(langCsvim.contains("\"table\": \"ORDERS_COUNTRY_LANG\""), "a language seed should target the <TABLE>_LANG table");
        String langCsv = contentOf("countries-bg.csv");
        assertTrue(langCsv.startsWith("Id,Name,Language"),
                "the language csv should carry Id + the referenced PascalCase translatable columns + Language, and leave GUID to the database");
        assertTrue(langCsv.contains("1,Афганистан,bg"), "the language csv should carry the translation rows");
        assertTrue(langCsvim.contains("\"keyColumns\""), "a language seed's rows are matched by Id and Language (#9595)");

        // A file seed (large authored data set) generates ONLY the .csvim, pointing at the
        // developer-owned CSV in its subfolder; no CSV body is generated (and none is scrubbed).
        String fileCsvim = contentOf("countries-extra.csvim");
        assertTrue(fileCsvim.contains("\"file\": \"/" + PROJECT + "/data/countries-extra.csv\""),
                "a file seed's csvim should point at the authored CSV");
        assertTrue(fileCsvim.contains("\"table\": \"ORDERS_COUNTRY\""), "a file seed still targets the entity's table");
        assertFalse(resource("countries-extra.csv").exists(), "a file seed must not generate a CSV body");
    }

    /**
     * A MUTUAL cross-model {@code generates} pair has no project to generate first (dirigible #6539):
     * the opportunities model mints a quotation into the quotations model, which holds a foreign key
     * back to the opportunity - so a fresh bootstrap used to be impossible without stripping the
     * create-from by hand, generating, and putting it back. The declared bootstrap pass is the whole
     * sequence: bootstrap here, generate the dependency, regenerate here.
     */
    @Test
    void mutual_cross_model_generates_bootstraps() {
        writeIntent(MUTUAL_SOURCE_INTENT);
        writeDependencyIntent(MUTUAL_TARGET_INTENT);

        // The refusal below is about the ABSENCE of the owner model, in either of the two places
        // ownerModelExists reads - so state that as a precondition rather than let a leftover from an
        // earlier test in this class turn the 422 into an unexplained 200 (see removeProject()).
        assertFalse(resourceOf(DEPENDENCY_PROJECT_PATH + "/quotations.model").exists(),
                "the workspace copy of the dependency model must be gone before a bootstrap pass is expected");
        assertFalse(resourceOf(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + DEPENDENCY_PROJECT + "/quotations.model").exists(),
                "the PUBLISHED copy of the dependency model must be gone too - a Generate publishes, so deleting the workspace"
                        + " project alone leaves an owner model the bootstrap check legitimately accepts");

        // 1. The default pass refuses - and says the one thing the generic cross-model message cannot,
        // namely that this pass would succeed if it were allowed to skip the create-from.
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(422)
                                                 .body("bootstrap", equalTo(true))
                                                 .body("issues", hasItem(containsString("mutual cross-model cycle"))));

        // 2. The bootstrap pass emits the model and names what it left out.
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL + "&bootstrap=true")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("warnings", hasItem(containsString("quotation-from-opportunity"))));
        assertTrue(resource("opportunities.model").exists(),
                "the bootstrap pass must generate everything the create-from does not depend on");
        assertFalse(resource("opportunities.glue").exists(),
                "the skipped create-from was this model's only glue, so no .glue is emitted yet");
        // Both halves of a create-from make the same decision: a button whose server controller was
        // left out would be a click that 404s.
        assertFalse(resource("quotation-from-opportunity-generate-action.extension").exists(),
                "the client button must be skipped with the controller it calls");

        // 3. The dependency can now be generated: it resolves its foreign key against the model the
        // bootstrap pass just wrote - the half of the cycle that was unreachable before.
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(DEPENDENCY_GENERATE_URL)
                                                 .then()
                                                 .statusCode(200));

        // 4. And the ordinary pass now completes the cycle, with nothing left to warn about.
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE_URL)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("warnings", not(hasItem(containsString("quotation-from-opportunity")))));
        String glue = contentOf("opportunities.glue");
        assertTrue(glue.contains("\"name\": \"quotation-from-opportunity\""),
                "the create-from must be emitted once its target model exists");
        assertTrue(glue.contains("\"toModel\": \"quotations\""), "the emitted create-from must point at the owner model");
        assertTrue(resource("quotation-from-opportunity-generate-action.extension").exists(), "and the button comes back with it");
    }

    /** The source half of the mutual pair: it mints a document into a model it does not own. */
    private static final String MUTUAL_SOURCE_INTENT = """
            name: opportunities
            uses:
              - { model: quotations }
            entities:
              - name: Opportunity
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string,  length: 200 }
            generates:
              - name: quotation-from-opportunity
                from: Opportunity
                to: Quotation
                uses: quotations
                map:
                  Subject: subject
                  Opportunity: id
            """;

    /** The target half: it holds the foreign key back, which is what closes the cycle. */
    private static final String MUTUAL_TARGET_INTENT = """
            name: quotations
            uses:
              - { model: opportunities, project: intent-test }
            entities:
              - name: Quotation
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string,  length: 200 }
                relations:
                  - { name: Opportunity, kind: manyToOne, to: Opportunity, model: opportunities }
            """;

    private void writeDependencyIntent(String yaml) {
        String path = DEPENDENCY_PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(yaml.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, yaml.getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Both copies of every project this class writes - the workspace one AND the published one.
     *
     * <p>
     * Deleting the workspace project is not the whole cleanup: a Generate runs the project's
     * {@code .settings} recipes through {@code ModelGenerationService}, which PUBLISHES the project
     * once it has written them, so every generating test here leaves a {@code /registry/public/
     * <project>} copy behind. That copy is a real deployment, not a cache - the IDE draws the same
     * distinction with its "Delete" and "Delete &amp; Unpublish" buttons - and
     * {@code CrossModelSupport.ownerModelExists} deliberately accepts a published {@code .model} as the
     * owner model, it being the only copy a prepackaged module ever has. Left behind, it makes the next
     * test's cross-model owner resolve against the previous test's output: that is how
     * {@link #mutual_cross_model_generates_bootstraps()} stopped seeing its bootstrap refusal as soon
     * as another test in this class generated the shared dependency project.
     */
    @AfterEach
    void removeProject() {
        removeProject(PROJECT_PATH, PROJECT);
        removeProject(DEPENDENCY_PROJECT_PATH, DEPENDENCY_PROJECT);
        removeProject(OWNER_PROJECT_PATH, OWNER_PROJECT);
    }

    private void removeProject(String projectPath, String projectName) {
        if (repository.hasCollection(projectPath)) {
            repository.removeCollection(projectPath);
        }
        publisherService.unpublish(projectName);
    }
}
