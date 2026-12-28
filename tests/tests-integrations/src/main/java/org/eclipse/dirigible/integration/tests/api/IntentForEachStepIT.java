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
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionParticipant;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.mail.GreenMailConfig;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.flowable.engine.ProcessEngine;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.GreenMailUtil;

import jakarta.mail.internet.MimeMessage;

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
    private static final String CARE = "linecare";
    private static final String CARE_API = "/services/java/" + CARE + "/gen/" + CARE + "/api";
    private static final String CARE_ORDERS = CARE_API + "/salesorder/SalesOrderController";
    private static final String CARE_LINES = CARE_API + "/salesorder/OrderLineController";
    private static final String KEEPER = "line-keeper@example.com";
    private static final String APPROVER = "line-approver";
    private static final String AUDITOR = "line-auditor";
    private static final String PASSWORD = "for-each-step-it-password";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ORDERS = API + "/salesorder/SalesOrderController";
    private static final String LINES = API + "/salesorder/OrderLineController";
    private static final String CANCEL = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/CancelOrderTransition/run";
    private static final String TASKS = "/services/inbox/tasks";
    private static final String INSTANCE = "/services/bpm/bpm-processes/instance/";
    private static final String COMPLETE = "{\"action\":\"COMPLETE\",\"data\":{\"action\":\"confirm\"}}";
    private static final long TIMEOUT_SECONDS = 90;

    static {
        GreenMailConfig.configureDirigibleEmailService();
    }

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


    /** What a row's own steps can do beside the plain ones, and a second process on the same record. */
    private static final String CARE_YAML = """
            name: linecare
            description: per-row flow fixture - each line has a keeper who answers for it

            entities:
              - name: LineState
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, required: true, unique: true, length: 100 }

              - name: SalesOrder
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: customer, type: string, length: 100 }
                  - { name: told,     type: string, length: 20 }
                  - { name: state,    type: string, length: 20 }

              - name: OrderLine
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: product,     type: string, length: 100 }
                  - { name: quantity,    type: integer }
                  - { name: answerUntil, type: date }
                  - { name: decidedBy,   type: string, length: 100 }
                  - { name: decidedAt,   type: timestamp }
                  - { name: reminded,    type: string, length: 20 }
                  - { name: outcome,     type: string, length: 20 }
                  - { name: audited,     type: string, length: 20 }
                relations:
                  - { name: SalesOrder, kind: manyToOne, to: SalesOrder, composition: true, required: true }
                  - { name: Keeper,     kind: manyToOne, to: Employee }
                  - { name: State,      kind: manyToOne, to: LineState, init: 1 }

            processes:
              - name: Care
                trigger: { onCreate: SalesOrder }
                steps:
                  - { name: submit, kind: userTask, args: { assignee: warehouse, form: SubmitOrder } }
                  - { name: lines, kind: forEach, args: { rows: OrderLine, step: ask, next: approve } }
                  - name: ask
                    kind: userTask
                    args:
                      assignee: { path: Keeper, fallback: Substitute }
                      form: AskLine
                      onClaim: { setRelationField: State, value: 2 }
                      onUnclaim: { setRelationField: State, value: 1 }
                      stamp: { by: decidedBy, at: decidedAt }
                      timeout: { after: PT5S, then: remind }
                      expire: { until: answerUntil, then: overdue }
                      next: inform
                  - { name: remind,  kind: serviceTask, args: { setField: reminded, value: again, next: join } }
                  - { name: overdue, kind: serviceTask, args: { setField: outcome, value: overdue, next: join } }
                  - { name: inform,  kind: serviceTask, args: { notify: { channel: email, to: Keeper.email,
                      subject: "Line {product}", body: "For {record.customer}" }, next: tell } }
                  - { name: tell,    kind: serviceTask, args: { setField: record.told, value: heard, next: check } }
                  - { name: check,   kind: serviceTask, args: { delegate: custom.linecare.CheckLine, next: checked } }
                  - { name: checked, kind: serviceTask, args: { setField: outcome, value: checked, next: join } }
                  - { name: approve, kind: userTask, args: { assignee: Approver, separateFrom: ask, form: ApproveOrder } }
                  - { name: done,    kind: serviceTask, args: { setField: state, value: done } }

              # The same record, the same rows and the same step names.
              - name: Audit
                trigger: { onCreate: SalesOrder }
                steps:
                  - { name: submit, kind: userTask, args: { assignee: warehouse, form: SubmitOrder } }
                  - { name: lines,  kind: forEach, args: { rows: OrderLine, step: ask, next: end } }
                  - { name: ask,    kind: userTask, args: { assignee: Auditor, form: AskLine, next: noted } }
                  - { name: noted,  kind: serviceTask, args: { setField: audited, value: noted, next: join } }

            forms:
              - { name: SubmitOrder,  forEntity: SalesOrder, fields: [customer], actions: [confirm] }
              - { name: ApproveOrder, forEntity: SalesOrder, fields: [customer], actions: [confirm] }
              - { name: AskLine,      forEntity: OrderLine, fields: [product], actions: [confirm] }

            permissions:
              - { role: warehouse,  can: [SalesOrder:write, OrderLine:write] }
              - { role: Substitute, can: [SalesOrder:write, OrderLine:write] }
              - { role: Approver,   can: [SalesOrder:write, OrderLine:write] }
              - { role: Auditor,    can: [SalesOrder:write, OrderLine:write] }

            seeds:
              - name: line-states
                entity: LineState
                rows:
                  - { id: 1, name: Open }
                  - { id: 2, name: Taken }
            """;

    /** The application a release later: a row has one more step, which writes a field that is new. */
    private static final String CARE_CHANGED_YAML =
            CARE_YAML.replace("- { name: audited,     type: string, length: 20 }",
                    "- { name: audited,     type: string, length: 20 }\n      - { name: packed,      type: string, length: 20 }")
                     .replace("setField: outcome, value: checked, next: join", "setField: outcome, value: checked, next: packing")
                     .replace("      - { name: approve, kind: userTask",
                             "      - { name: packing, kind: serviceTask, args: { setField: packed, value: packed, next: join } }\n"
                                     + "      - { name: approve, kind: userTask");

    private static final String CHECK_LINE = """
            package custom.linecare;

            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            import gen.linecare.data.salesorder.OrderLineEntity;
            import gen.linecare.data.salesorder.OrderLineRepository;

            public class CheckLine implements JavaDelegate {

                @Override
                public void execute(DelegateExecution execution) {
                    OrderLineEntity line = new OrderLineRepository().findById(((Number) execution.getVariable("Id")).intValue());
                    if (line.Quantity < 0) {
                        throw new IllegalStateException("[" + line.Product + "] cannot be counted");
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

    @Autowired
    private GreenMail greenMail;

    @Test
    void each_line_of_an_order_goes_its_own_way() {
        DirigibleTestTenant second = new DirigibleTestTenant("linewise-second");
        createTenants(second);
        waitForTenantProvisioning(second);
        securityUtil.assignAllSystemRolesToUser(second.getUsername(), second.getId());
        write(PROJECT, "custom/linewise/ReserveLine.java", RESERVE_LINE);
        write(PROJECT, "custom/linewise/ConfirmLine.java", CONFIRM_LINE);
        deploy(PROJECT, INTENT_YAML);

        new Drive(DirigibleTestTenant.createDefaultTenant()).everyCase();
        // The rows of the other tenant have the same ids as those of the first.
        Drive other = new Drive(second);
        other.anOrderWithoutLinesPassesAtOnce();
        other.aLineThatFailsIsAskedAboutWhileTheOthersGoOn();
        other.suspendedWithItsTenantItGoesOnWhereItStood();
    }

    /**
     * What a user task, a notify and a setter of a chain do on their row at run time, what an operator
     * does about failed rows, and that instances survive the application changing under them.
     */
    @Test
    void each_line_has_its_keeper_and_its_own_failures() throws Exception {
        write(CARE, "custom/linecare/CheckLine.java", CHECK_LINE);
        deploy(CARE, CARE_YAML);
        securityUtil.createUserInDefaultTenant(KEEPER, PASSWORD, "Approver");
        securityUtil.createUserInDefaultTenant(APPROVER, PASSWORD, "Approver");
        securityUtil.createUserInDefaultTenant(AUDITOR, PASSWORD, "Auditor");

        new Care().everyCase();
    }

    /** The cases of the second fixture, each step taken as the person it is for. */
    private final class Care {

        private int keeper;

        private void everyCase() throws Exception {
            keeper = create("/employee/EmployeeController", "{\"Email\":\"" + KEEPER + "\"}");
            theKeeperAnswersForTheLineAndNotForTheOrder();
            aLineNobodyAnswersIsOverdue();
            oneFailedLineIsActedOnByItself();
            tooManyLinesStopTheStep();
            startedBeforeAReleaseALineEndsAfterIt();
        }

        private void theKeeperAnswersForTheLineAndNotForTheOrder() throws Exception {
            int order = order();
            int kept = line(order, "chair", 1, ",\"Keeper\":" + keeper);
            int open = line(order, "lamp", 1, "");
            submit(order, "Care");
            submit(order, "Audit");

            // The walk is the row's: the keeper has the one line, the group the other.
            String task = taskOf(KEEPER, "assignee", order, "Care", kept);
            String substitutes = taskOf("admin", "groups", order, "Care", open);
            assertNoTaskOf(KEEPER, "groups", substitutes);

            act(KEEPER, substitutes, COMPLETE, 403);

            // A claim marks the line; a task that names its person is claimed from the start.
            assertLine(kept, "State", equalTo(2));
            assertLine(open, "State", equalTo(1));
            act("admin", substitutes, "{\"action\":\"CLAIM\"}", 200);
            assertLine(open, "State", equalTo(2));
            act("admin", substitutes, "{\"action\":\"UNCLAIM\"}", 200);
            assertLine(open, "State", equalTo(1));
            assertLine(kept, "State", equalTo(2));
            // The reminder comes beside the task.
            assertLine(kept, "Reminded", equalTo("again"));
            assertLine(open, "Reminded", equalTo("again"));

            act(KEEPER, task, COMPLETE, 200);
            assertLine(kept, "Outcome", equalTo("checked"));
            assertLine(kept, "DecidedBy", equalTo(KEEPER));
            assertLine(kept, "DecidedAt", notNullValue());
            assertLine(open, "DecidedBy", nullValue());
            property(CARE_ORDERS, order, "Told", equalTo("heard"));
            assertMail("Line chair", "For ACME");

            answer(substitutes);
            assertLine(open, "Outcome", equalTo("checked"));
            assertLine(open, "DecidedBy", equalTo("admin"));

            // Whoever answered for a line is kept off the order's approval, on another record.
            String approve = taskOf("admin", "groups", order, "Care", order, "Approve");
            act(KEEPER, approve, COMPLETE, 409);
            act(APPROVER, approve, COMPLETE, 200);
            property(CARE_ORDERS, order, "State", equalTo("done"));

            // The other process on the order stands where it stood, with a task per line for its role.
            assertLine(kept, "Audited", nullValue());
            String audited = taskOf(AUDITOR, "groups", order, "Audit", kept);
            String deleted = taskOf(AUDITOR, "groups", order, "Audit", open);
            assertNoTaskOf(APPROVER, "groups", audited);
            act(APPROVER, audited, COMPLETE, 403);
            act(AUDITOR, audited, COMPLETE, 200);
            assertLine(kept, "Audited", equalTo("noted"));
            as("admin", () -> given().when()
                                     .delete(CARE_LINES + "/" + open)
                                     .then()
                                     .statusCode(lessThan(300)));
            assertNoTaskOf(AUDITOR, "groups", deleted);
            assertEnded(order, "Audit");
        }

        private void aLineNobodyAnswersIsOverdue() {
            int order = order();
            int late = line(order, "desk", 1, ",\"AnswerUntil\":\"2020-01-31\"");
            submit(order, "Care");

            assertLine(late, "Outcome", equalTo("overdue"));
            act("admin", taskOf("admin", "groups", order, "Care", order, "Approve"), COMPLETE, 200);
            property(CARE_ORDERS, order, "State", equalTo("done"));
        }

        private void oneFailedLineIsActedOnByItself() {
            int order = order();
            int skipped = line(order, "rug", -1, "");
            int retried = line(order, "vase", -1, "");
            submit(order, "Care");
            for (int line : new int[] {skipped, retried}) {
                answer(taskOf("admin", "groups", order, "Care", line));
            }
            String instance = instance(order, "Care");
            List<Map<String, Object>> failed = failedSteps(instance, 2);
            assertEquals(List.of("check", "check"), failed.stream()
                                                          .map(job -> job.get("elementId"))
                                                          .toList());

            // Which of the two is not guessed, and a job of nothing here is refused.
            operate(instance, "{\"action\":\"SKIP\"}", 409);
            operate(instance, "{\"action\":\"SKIP\",\"jobId\":\"no-such-job\"}", 409);
            operate(instance, "{\"action\":\"SKIP\",\"jobId\":\"" + jobOf(failed, "rug") + "\"}", 200);
            assertLine(skipped, "Outcome", equalTo("checked"));
            assertLine(retried, "Outcome", nullValue());

            // Tried in vain, the step is still to be done, and once it can be it is - nothing after it is
            // passed over.
            operate(instance, "{\"action\":\"RETRY\"}", 200);
            assertEquals(jobOf(failedSteps(instance, 1), "vase"), failedSteps(instance, 1).get(0)
                                                                                          .get("id"));
            as("admin", () -> given().contentType("application/json")
                                     .body("{\"Id\":" + retried + ",\"SalesOrder\":" + order + ",\"Product\":\"vase\",\"Quantity\":1}")
                                     .when()
                                     .put(CARE_LINES + "/" + retried)
                                     .then()
                                     .statusCode(200));
            operate(instance, "{\"action\":\"RETRY\"}", 200);
            assertLine(retried, "Outcome", equalTo("checked"));
        }

        private void tooManyLinesStopTheStep() {
            int order = order();
            int line = line(order, "chair", 1, "");
            line(order, "lamp", 1, "");
            DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.setIntValue(1);
            submit(order, "Care");
            String instance = instance(order, "Care");

            Map<String, Object> job = failedSteps(instance, 1).get(0);
            assertTrue(String.valueOf(job.get("exceptionMessage"))
                             .contains(DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.getKey()),
                    job.toString());
            // Passed over, the step would have no rows.
            operate(instance, "{\"action\":\"SKIP\"}", 409);

            DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.setIntValue(500);
            operate(instance, "{\"action\":\"RETRY\"}", 200);
            taskOf("admin", "groups", order, "Care", line);
        }

        /**
         * An instance runs the definition it started with, on the classes of the application as it is now.
         */
        private void startedBeforeAReleaseALineEndsAfterIt() {
            int before = order();
            int answered = line(before, "chair", 1, "");
            int deleted = line(before, "lamp", 1, "");
            submit(before, "Care");
            String task = taskOf("admin", "groups", before, "Care", answered);
            String gone = taskOf("admin", "groups", before, "Care", deleted);

            deploy(CARE, CARE_CHANGED_YAML);

            answer(task);
            assertLine(answered, "Outcome", equalTo("checked"));
            as("admin", () -> given().when()
                                     .delete(CARE_LINES + "/" + deleted)
                                     .then()
                                     .statusCode(lessThan(300)));
            assertNoTaskOf("admin", "groups", gone);
            taskOf("admin", "groups", before, "Care", before, "Approve");
            // The step the release added is not in the definition this order started with.
            assertLine(answered, "Packed", nullValue());

            int after = order();
            int packed = line(after, "chair", 1, "");
            submit(after, "Care");
            answer(taskOf("admin", "groups", after, "Care", packed));
            assertLine(packed, "Packed", equalTo("packed"));
        }

        private int order() {
            return create("/salesorder/SalesOrderController", "{\"Customer\":\"ACME\"}");
        }

        private int line(int order, String product, int quantity, String more) {
            return create("/salesorder/OrderLineController",
                    "{\"SalesOrder\":" + order + ",\"Product\":\"" + product + "\",\"Quantity\":" + quantity + more + "}");
        }

        private int create(String controller, String body) {
            AtomicInteger id = new AtomicInteger();
            as("admin", () -> id.set(given().contentType("application/json")
                                            .body(body)
                                            .when()
                                            .post(CARE_API + controller)
                                            .then()
                                            .statusCode(200)
                                            .extract()
                                            .path("Id")));
            return id.get();
        }

        private void submit(int order, String process) {
            act("admin", taskOf("admin", "groups", order, process, order, "Submit"), COMPLETE, 200);
        }

        private String taskOf(String user, String type, int order, String process, int line) {
            return taskOf(user, type, order, process, line, "Ask");
        }

        /** The person's task about the one record - a line, or the order itself. */
        private String taskOf(String user, String type, int order, String process, int record, String name) {
            AtomicReference<String> found = new AtomicReference<>();
            as(user, () -> {
                List<Map<String, Object>> tasks = given().when()
                                                         .get(TASKS + "?type=" + type + "&limit=1000")
                                                         .then()
                                                         .statusCode(200)
                                                         .extract()
                                                         .path("$");
                found.set(tasks.stream()
                               .filter(task -> String.valueOf(order)
                                                     .equals(task.get("processInstanceBusinessKey")))
                               .filter(task -> name.equals(task.get("name")) && String.valueOf(task.get("processDefinitionId"))
                                                                                      .startsWith(process + ":"))
                               .filter(task -> String.valueOf(record)
                                                     .equals(subject(task, "id")))
                               .map(task -> String.valueOf(task.get("id")))
                               .findFirst()
                               .orElse(null));
                assertNotNull(found.get(),
                        "[" + user + "] has no [" + name + "] task of [" + process + "] about [" + record + "] in " + tasks);
            });
            return found.get();
        }

        private void assertNoTaskOf(String user, String type, String task) {
            as(user, () -> given().when()
                                  .get(TASKS + "?type=" + type + "&limit=1000")
                                  .then()
                                  .statusCode(200)
                                  .body("find { it.id == '" + task + "' }", nullValue()));
        }

        /** A member of the group answers for a line: the claim marks it, and is needed for that. */
        private void answer(String task) {
            act("admin", task, "{\"action\":\"CLAIM\"}", 200);
            act("admin", task, COMPLETE, 200);
        }

        /**
         * Sent once: repeated until it answers as expected, a refusal would hide what an earlier try did.
         */
        private void act(String user, String task, String body, int status) {
            restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                     .body(body)
                                                     .when()
                                                     .post(TASKS + "/" + task)
                                                     .then()
                                                     .statusCode(status),
                    "localhost", user, password(user));
        }

        private void operate(String instance, String body, int status) {
            restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                     .body(body)
                                                     .when()
                                                     .post(INSTANCE + instance)
                                                     .then()
                                                     .statusCode(status));
        }

        private String instance(int order, String process) {
            return processEngine.getRuntimeService()
                                .createProcessInstanceQuery()
                                .processDefinitionKey(process)
                                .processInstanceBusinessKey(String.valueOf(order))
                                .singleResult()
                                .getId();
        }

        private List<Map<String, Object>> failedSteps(String instance, int count) {
            AtomicReference<List<Map<String, Object>>> jobs = new AtomicReference<>();
            as("admin", () -> jobs.set(given().when()
                                              .get(INSTANCE + instance + "/jobs")
                                              .then()
                                              .statusCode(200)
                                              .body("size()", equalTo(count))
                                              .extract()
                                              .path("$")));
            return jobs.get();
        }

        private String jobOf(List<Map<String, Object>> jobs, String product) {
            return jobs.stream()
                       .filter(job -> String.valueOf(job.get("exceptionMessage"))
                                            .contains("[" + product + "]"))
                       .map(job -> String.valueOf(job.get("id")))
                       .findFirst()
                       .orElseThrow();
        }

        private void assertLine(int line, String property, Matcher<?> value) {
            property(CARE_LINES, line, property, value);
        }

        private void property(String controller, int id, String property, Matcher<?> value) {
            as("admin", () -> given().when()
                                     .get(controller + "/" + id)
                                     .then()
                                     .statusCode(200)
                                     .body(property, value));
        }

        private void assertEnded(int order, String process) {
            await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                   .until(() -> processEngine.getRuntimeService()
                                             .createProcessInstanceQuery()
                                             .processDefinitionKey(process)
                                             .processInstanceBusinessKey(String.valueOf(order))
                                             .count() == 0);
        }

        private void assertMail(String subject, String body) throws Exception {
            for (MimeMessage message : greenMail.getReceivedMessages()) {
                if (subject.equals(message.getSubject())) {
                    assertEquals(KEEPER, message.getAllRecipients()[0].toString());
                    assertTrue(GreenMailUtil.getBody(message)
                                            .contains(body));
                    return;
                }
            }
            throw new AssertionError("no message [" + subject + "]");
        }

        private void as(String user, Runnable request) {
            restAssuredExecutor.execute(request::run, user, password(user), TIMEOUT_SECONDS);
        }

        private static String password(String user) {
            return "admin".equals(user) ? "admin" : PASSWORD;
        }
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
            int asked = line(order, "missing shelf", 1);
            submit(order);
            Map<String, Object> ask = askAbout(order, waiting);
            String instance = String.valueOf(ask.get("processInstanceId"));
            Map<String, Object> dropped = askAbout(order, asked);
            as(() -> given().when()
                            .get(INSTANCE + ask.get("processInstanceId") + "/jobs")
                            .then()
                            .statusCode(200)
                            .body("size()", equalTo(1)));

            changeStatus(TenantStatus.SUSPENDED);
            processes().suspend(tenant.getId());
            changeStatus(TenantStatus.PROVISIONED);
            // The tenant takes requests again, its instances are not resumed yet.
            delete(LINES, failing);
            delete(LINES, asked);
            await().atMost(Duration.ofSeconds(TIMEOUT_SECONDS))
                   .until(() -> processEngine.getManagementService()
                                             .createSuspendedJobQuery()
                                             .processInstanceId(instance)
                                             .handlerType("dirigible-row-withdrawal")
                                             .count() == 2);
            assertEquals(List.of(), processEngine.getRuntimeService()
                                                 .createProcessInstanceQuery()
                                                 .processInstanceTenantId(tenant.getId())
                                                 .active()
                                                 .list());
            processes().resume(tenant.getId());

            assertNoTask(dropped);
            complete(ask, "{\"action\":\"skip\"}");
            assertLine(waiting, "Outcome", equalTo("skipped"));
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

        private Map<String, Object> askAbout(int order, int line) {
            return taskWhere(order, "Ask", "it.subject.id.toString() == '" + line + "'");
        }

        private Map<String, Object> taskOtherThan(int order, Map<String, Object> done) {
            return taskWhere(order, String.valueOf(done.get("name")), "it.id != '" + done.get("id") + "'");
        }

        /**
         * One order's task of the given name, found by the business key of the trigger. The other fixture's
         * instances outlive their project, and its orders have the same ids.
         */
        private Map<String, Object> taskWhere(int order, String name, String condition) {
            AtomicReference<Map<String, Object>> found = new AtomicReference<>();
            as(() -> {
                Map<String, Object> task = given().when()
                                                  .get(TASKS + "?type=groups")
                                                  .then()
                                                  .statusCode(200)
                                                  .extract()
                                                  .path("find { it.processDefinitionId.startsWith('Reservation:') && it.processInstanceBusinessKey == '"
                                                          + order + "' && it.name == '" + name + "' && " + condition + " }");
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

    private void deploy(String project, String intent) {
        write(project, "app.intent", intent);
        generateProject(project);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void generateProject(String project) {
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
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

    private void write(String project, String path, String content) {
        String location = projectPath(project) + "/" + path;
        IResource existing = repository.getResource(location);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(location, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.setIntValue(500);
        for (String project : List.of(PROJECT, CARE)) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(greaterThanOrEqualTo(200)));
            if (repository.hasCollection(projectPath(project))) {
                repository.removeCollection(projectPath(project));
            }
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
