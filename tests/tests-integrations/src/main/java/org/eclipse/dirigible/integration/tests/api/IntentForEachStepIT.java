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
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.base.tenant.TenantSuspensionParticipant;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.flowable.engine.ProcessEngine;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A chain of steps run once per row - issue #9891, {@code kind: forEach}.
 *
 * <p>
 * The lines of an order are reserved one by one: a line that cannot be is retried and then asked
 * about, while the other lines go on. The test compiles and runs the generated delegates and the
 * listener of a deleted line, and drives the process over HTTP only - in two tenants, with a failed
 * line restarted from the Processes page, and with the whole process cancelled and suspended.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentForEachStepIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "linewise";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ORDERS = API + "/salesorder/SalesOrderController";
    private static final String LINES = API + "/salesorder/OrderLineController";
    private static final String CANCEL = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/CancelOrderTransition/run";
    private static final String TASKS = "/services/inbox/tasks";
    private static final String INSTANCE = "/services/bpm/bpm-processes/instance/";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML =
            """
                    name: linewise
                    description: per-row flow fixture - the lines of an order are reserved one by one

                    entities:
                      - name: OrderStatus
                        kind: setting
                        fields:
                          - { name: id,   type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string, required: true, length: 100 }

                      - name: SalesOrder
                        fields:
                          - { name: id,       type: integer, primaryKey: true, generated: true }
                          - { name: customer, type: string, length: 100 }
                          - { name: state,    type: string, length: 20 }
                        relations:
                          - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }

                      - name: OrderLine
                        fields:
                          - { name: id,       type: integer, primaryKey: true, generated: true }
                          - { name: product,  type: string, length: 100 }
                          - { name: quantity, type: integer }
                          - { name: reserved, type: integer }
                          - { name: outcome,  type: string, length: 20 }
                          - { name: shipment, type: string, length: 20 }
                        relations:
                          - { name: SalesOrder, kind: manyToOne, to: SalesOrder, composition: true, required: true }

                    processes:
                      - name: Reservation
                        trigger: { onCreate: SalesOrder }
                        abortOn: { status: 3 }
                        steps:
                          - { name: submit, kind: userTask, args: { assignee: warehouse, form: SubmitOrder } }

                          - { name: lines, kind: forEach, args: { rows: OrderLine, step: reserve, next: shipping } }
                          - name: reserve
                            kind: serviceTask
                            args: { delegate: custom.linewise.ReserveLine, retry: { count: 1, every: PT1S }, onError: ask, next: confirm }
                          - { name: ask,      kind: userTask,    args: { assignee: warehouse, form: ResolveLine, next: asked } }
                          - { name: asked,    kind: decision,    args: { if: "action == 'retry'", then: reserve, else: skipped } }
                          - { name: skipped,  kind: serviceTask, args: { setField: outcome, value: skipped, next: join } }
                          # No onError: what fails here is an operator's.
                          - { name: confirm,  kind: serviceTask, args: { delegate: custom.linewise.ConfirmLine, next: reserved } }
                          - { name: reserved, kind: serviceTask, args: { setField: outcome, value: reserved, next: join } }

                          - { name: shipping, kind: forEach, args: { rows: OrderLine, step: size, next: decide } }
                          - { name: size,     kind: decision,    args: { if: "quantity > 5 && record.customer == 'ACME'", then: pallet, else: parcel } }
                          - { name: pallet,   kind: serviceTask, args: { setField: shipment, value: pallet, next: join } }
                          - { name: parcel,   kind: serviceTask, args: { setField: shipment, value: parcel, next: join } }

                          - { name: decide,   kind: decision,    args: { if: "linesResult == 'complete'", then: done, else: nothing } }
                          - { name: done,     kind: serviceTask, args: { setField: state, value: done, next: end } }
                          - { name: nothing,  kind: serviceTask, args: { setField: state, value: nothing, next: end } }

                    transitions:
                      - { name: CancelOrder, forEntity: SalesOrder, from: [1], setStatus: 3, label: Cancel }

                    forms:
                      - { name: SubmitOrder, forEntity: SalesOrder, fields: [customer], actions: [submit] }
                      - { name: ResolveLine, forEntity: OrderLine, fields: [product], editable: [product], actions: [retry, skip] }

                    permissions:
                      - { role: warehouse, description: Warehouse, can: [SalesOrder:read] }

                    seeds:
                      - name: order-statuses
                        entity: OrderStatus
                        rows:
                          - { id: 1, name: Open }
                          - { id: 3, name: Cancelled }
                    """;

    /** Reserves a line once, and counts how often it did - a line that is through is never repeated. */
    private static final String RESERVE_LINE = """
            package custom.linewise;

            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            import gen.linewise.data.salesorder.OrderLineEntity;
            import gen.linewise.data.salesorder.OrderLineRepository;

            public class ReserveLine implements JavaDelegate {

                @Override
                public void execute(DelegateExecution execution) {
                    OrderLineRepository lines = new OrderLineRepository();
                    OrderLineEntity line = lines.findById(((Number) execution.getVariable("Id")).intValue());
                    if (line.Product.startsWith("missing")) {
                        throw new IllegalStateException("[" + line.Product + "] is out of stock");
                    }
                    line.Reserved = line.Reserved == null ? 1 : line.Reserved + 1;
                    lines.updateWithoutEvent(line);
                }
            }
            """;

    private static final String CONFIRM_LINE = """
            package custom.linewise;

            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            import gen.linewise.data.salesorder.OrderLineEntity;
            import gen.linewise.data.salesorder.OrderLineRepository;

            public class ConfirmLine implements JavaDelegate {

                @Override
                public void execute(DelegateExecution execution) {
                    OrderLineEntity line = new OrderLineRepository().findById(((Number) execution.getVariable("Id")).intValue());
                    if (line.Quantity < 0) {
                        throw new IllegalStateException("a line of [" + line.Quantity + "] cannot be confirmed");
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

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private List<TenantSuspensionParticipant> suspensionParticipants;

    @Autowired
    private TenantService tenantService;

    @Autowired
    private ProcessEngine processEngine;

    @Test
    void each_line_of_an_order_goes_its_own_way() {
        DirigibleTestTenant second = new DirigibleTestTenant("linewise-second");
        createTenants(second);
        waitForTenantProvisioning(second);
        securityUtil.assignAllSystemRolesToUser(second.getUsername(), second.getId());
        write("app.intent", INTENT_YAML);
        write("custom/linewise/ReserveLine.java", RESERVE_LINE);
        write("custom/linewise/ConfirmLine.java", CONFIRM_LINE);
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        new Drive(DirigibleTestTenant.createDefaultTenant()).everyCase();
        // The rows of the other tenant have the same ids as those of the first.
        Drive other = new Drive(second);
        other.anOrderWithoutLinesPassesAtOnce();
        other.aLineThatFailsIsAskedAboutWhileTheOthersGoOn();
        other.suspendedWithItsTenantItGoesOnWhereItStood();
    }

    /** The cases, as the people of one tenant. */
    private final class Drive {

        private final DirigibleTestTenant tenant;

        private Drive(DirigibleTestTenant tenant) {
            this.tenant = tenant;
        }

        private void everyCase() {
            anOrderWithoutLinesPassesAtOnce();
            aLineThatFailsIsAskedAboutWhileTheOthersGoOn();
            aSkippedLineIsThroughToo();
            aDeletedLineIsNotWaitedFor();
            withEveryLineDeletedNothingIsLeft();
            aLineOfItsOwnFailureIsRestartedFromTheProcessesPage();
            cancellingTheOrderCancelsItsLines();
            deletingTheOrderEndsItsLines();
        }

        private void anOrderWithoutLinesPassesAtOnce() {
            int order = submitted("Initech");

            assertOrder(order, "State", equalTo("nothing"));
        }

        private void aLineThatFailsIsAskedAboutWhileTheOthersGoOn() {
            int order = order("ACME");
            int first = line(order, "chair", 2);
            int missing = line(order, "missing table", 9);
            int last = line(order, "lamp", 7);
            submit(order);

            // The task is about the line, not about the order.
            Map<String, Object> ask = task(order, "Ask");
            assertEquals(String.valueOf(missing), subject(ask, "id"));
            assertThatTaskReads(ask, "/OrderLineController");
            assertLine(first, "Outcome", equalTo("reserved"));
            assertLine(last, "Outcome", equalTo("reserved"));
            assertLine(missing, "Outcome", nullValue());
            assertOrder(order, "State", nullValue());

            // Still out of stock: it comes back, a second time.
            complete(ask, "{\"action\":\"retry\",\"Product\":\"missing again\"}");
            Map<String, Object> again = taskOtherThan(order, ask);
            assertLine(missing, "Product", equalTo("missing again"));
            complete(again, "{\"action\":\"retry\",\"Product\":\"table\"}");

            assertOrder(order, "State", equalTo("done"));
            assertLine(missing, "Outcome", equalTo("reserved"));
            assertLine(first, "Product", equalTo("chair"));
            for (int line : new int[] {first, missing, last}) {
                assertLine(line, "Reserved", equalTo(1));
            }
            // The second chain of the same process read each line and the order.
            assertLine(first, "Shipment", equalTo("parcel"));
            assertLine(missing, "Shipment", equalTo("pallet"));
            assertLine(last, "Shipment", equalTo("pallet"));
        }

        private void aSkippedLineIsThroughToo() {
            int order = order("Globex");
            int missing = line(order, "missing sofa", 9);
            submit(order);
            complete(task(order, "Ask"), "{\"action\":\"skip\"}");

            assertOrder(order, "State", equalTo("done"));
            assertLine(missing, "Outcome", equalTo("skipped"));
            assertLine(missing, "Shipment", equalTo("parcel"));
        }

        private void aDeletedLineIsNotWaitedFor() {
            int order = order("ACME");
            int kept = line(order, "chair", 1);
            int gone = line(order, "missing rug", 1);
            submit(order);
            Map<String, Object> ask = task(order, "Ask");

            delete(LINES, gone);

            assertOrder(order, "State", equalTo("done"));
            assertLine(kept, "Outcome", equalTo("reserved"));
            assertNoTask(ask);
        }

        private void withEveryLineDeletedNothingIsLeft() {
            int order = order("ACME");
            int gone = line(order, "missing vase", 1);
            submit(order);
            task(order, "Ask");

            delete(LINES, gone);

            assertOrder(order, "State", equalTo("nothing"));
        }

        private void aLineOfItsOwnFailureIsRestartedFromTheProcessesPage() {
            int order = order("ACME");
            int good = line(order, "chair", 1);
            int failing = line(order, "desk", -1);
            Map<String, Object> submit = task(order, "Submit");
            String instance = String.valueOf(submit.get("processInstanceId"));
            complete(submit, "{\"action\":\"submit\"}");

            as(() -> given().when()
                            .get(INSTANCE + instance + "/jobs")
                            .then()
                            .statusCode(200)
                            .body("size()", equalTo(1)));
            assertLine(good, "Outcome", equalTo("reserved"));
            assertLine(failing, "Outcome", nullValue());

            as(() -> given().contentType("application/json")
                            .body("{\"Id\":" + failing + ",\"SalesOrder\":" + order
                                    + ",\"Product\":\"desk\",\"Quantity\":1,\"Reserved\":1}")
                            .when()
                            .put(LINES + "/" + failing)
                            .then()
                            .statusCode(200));
            as(() -> given().contentType("application/json")
                            .body("{\"action\":\"RETRY\"}")
                            .when()
                            .post(INSTANCE + instance)
                            .then()
                            .statusCode(200));

            assertOrder(order, "State", equalTo("done"));
            assertLine(failing, "Outcome", equalTo("reserved"));
            // The restart is of the failed step, not of the line.
            assertLine(failing, "Reserved", equalTo(1));
            assertLine(good, "Reserved", equalTo(1));
        }

        private void cancellingTheOrderCancelsItsLines() {
            int order = order("ACME");
            line(order, "missing bed", 1);
            submit(order);
            Map<String, Object> ask = task(order, "Ask");

            as(() -> given().contentType("application/json")
                            .body("{\"id\":" + order + "}")
                            .when()
                            .post(CANCEL)
                            .then()
                            .statusCode(200));

            assertNoTask(ask);
            assertEnded(ask);
            assertOrder(order, "State", nullValue());
        }

        private void deletingTheOrderEndsItsLines() {
            int order = order("ACME");
            line(order, "missing bed", 1);
            submit(order);
            Map<String, Object> ask = task(order, "Ask");

            delete(ORDERS, order);

            assertNoTask(ask);
            assertEnded(ask);
        }

        private void suspendedWithItsTenantItGoesOnWhereItStood() {
            int order = order("ACME");
            int waiting = line(order, "missing bed", 1);
            int failing = line(order, "desk", -1);
            submit(order);
            Map<String, Object> ask = task(order, "Ask");
            as(() -> given().when()
                            .get(INSTANCE + ask.get("processInstanceId") + "/jobs")
                            .then()
                            .statusCode(200)
                            .body("size()", equalTo(1)));

            changeStatus(TenantStatus.SUSPENDED);
            processes().suspend(tenant.getId());
            assertEquals(List.of(), processEngine.getRuntimeService()
                                                 .createProcessInstanceQuery()
                                                 .processInstanceTenantId(tenant.getId())
                                                 .active()
                                                 .list());
            processes().resume(tenant.getId());
            changeStatus(TenantStatus.PROVISIONED);

            complete(task(order, "Ask"), "{\"action\":\"skip\"}");
            assertLine(waiting, "Outcome", equalTo("skipped"));
            delete(LINES, failing);
            assertOrder(order, "State", equalTo("done"));
        }

        private void changeStatus(TenantStatus status) {
            Tenant changed = tenantService.findById(tenant.getId())
                                          .orElseThrow();
            changed.setStatus(status);
            tenantService.save(changed);
        }

        private int submitted(String customer) {
            int order = order(customer);
            submit(order);
            return order;
        }

        private void submit(int order) {
            complete(task(order, "Submit"), "{\"action\":\"submit\"}");
        }

        private int order(String customer) {
            return create(ORDERS, "{\"Customer\":\"" + customer + "\"}");
        }

        private int line(int order, String product, int quantity) {
            return create(LINES, "{\"SalesOrder\":" + order + ",\"Product\":\"" + product + "\",\"Quantity\":" + quantity + "}");
        }

        private int create(String controller, String body) {
            AtomicInteger id = new AtomicInteger();
            as(() -> id.set(given().contentType("application/json")
                                   .body(body)
                                   .when()
                                   .post(controller)
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .path("Id")));
            return id.get();
        }

        private void delete(String controller, int id) {
            restAssuredExecutor.execute(tenant, () -> given().when()
                                                             .delete(controller + "/" + id)
                                                             .then()
                                                             .statusCode(greaterThanOrEqualTo(200))
                                                             .statusCode(lessThan(300)));
        }

        private void assertOrder(int order, String property, Matcher<?> value) {
            assertProperty(ORDERS, order, property, value);
        }

        private void assertLine(int line, String property, Matcher<?> value) {
            assertProperty(LINES, line, property, value);
        }

        private void assertProperty(String controller, int id, String property, Matcher<?> value) {
            as(() -> given().when()
                            .get(controller + "/" + id)
                            .then()
                            .statusCode(200)
                            .body(property, value));
        }

        private void complete(Map<String, Object> task, String data) {
            restAssuredExecutor.execute(tenant, () -> given().contentType("application/json")
                                                             .body("{\"action\":\"COMPLETE\",\"data\":" + data + "}")
                                                             .when()
                                                             .post(TASKS + "/" + task.get("id"))
                                                             .then()
                                                             .statusCode(200));
        }

        private Map<String, Object> task(int order, String name) {
            return taskWhere(order, name, "true");
        }

        private Map<String, Object> taskOtherThan(int order, Map<String, Object> done) {
            return taskWhere(order, String.valueOf(done.get("name")), "it.id != '" + done.get("id") + "'");
        }

        /** One order's task of the given name, found by the business key of the trigger. */
        private Map<String, Object> taskWhere(int order, String name, String condition) {
            AtomicReference<Map<String, Object>> found = new AtomicReference<>();
            as(() -> {
                Map<String, Object> task = given().when()
                                                  .get(TASKS + "?type=groups")
                                                  .then()
                                                  .statusCode(200)
                                                  .extract()
                                                  .path("find { it.processInstanceBusinessKey == '" + order + "' && it.name == '" + name
                                                          + "' && " + condition + " }");
                assertNotNull(task, "no [" + name + "] task for order [" + order + "] in tenant [" + tenant.getName() + "] yet");
                found.set(task);
            });
            return found.get();
        }

        private void assertThatTaskReads(Map<String, Object> task, String controller) {
            as(() -> given().when()
                            .get(TASKS + "/" + task.get("id") + "/variables")
                            .then()
                            .statusCode(200)
                            .body("variables.__entityUrl", containsString(controller)));
        }

        private void assertNoTask(Map<String, Object> task) {
            as(() -> given().when()
                            .get(TASKS + "?type=groups")
                            .then()
                            .statusCode(200)
                            .body("find { it.id == '" + task.get("id") + "' }", nullValue()));
        }

        private void assertEnded(Map<String, Object> task) {
            as(() -> given().when()
                            .get("/services/bpm/bpm-processes/instances?key=Reservation")
                            .then()
                            .statusCode(200)
                            .body("find { it.id == '" + task.get("processInstanceId") + "' }", nullValue()));
        }

        private void as(Runnable request) {
            restAssuredExecutor.execute(tenant, request::run, TIMEOUT_SECONDS);
        }
    }

    @SuppressWarnings("unchecked")
    private static String subject(Map<String, Object> task, String key) {
        return String.valueOf(((Map<String, Object>) task.get("subject")).get(key));
    }

    private TenantSuspensionParticipant processes() {
        return suspensionParticipants.stream()
                                     .filter(participant -> participant.getClass()
                                                                       .getSimpleName()
                                                                       .startsWith("BpmTenantSuspension"))
                                     .findFirst()
                                     .orElseThrow();
    }

    private void generateProject() {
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
    }

    private void write(String path, String content) {
        IResource existing = repository.getResource(PROJECT_PATH + "/" + path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(PROJECT_PATH + "/" + path, content.getBytes(StandardCharsets.UTF_8));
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
