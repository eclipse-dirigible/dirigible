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
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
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
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.flowable.engine.ProcessEngine;
import org.flowable.job.api.Job;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A wait that waits once per row - issue #9891, {@code forEach} on a {@code kind: wait} step.
 *
 * <p>
 * A request goes to several suppliers and closes when two have quoted or the time is up; then every
 * invitation is confirmed, which is a second such wait, on the rows themselves. The test compiles
 * and runs the generated delegates and listeners, and drives the process over HTTP only - in two
 * tenants, beside a second process on the same request.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentWaitForEachIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "tendering";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String REQUESTS = API + "/purchaserequest/PurchaseRequestController";
    private static final String INVITATIONS = API + "/purchaserequest/InvitationController";
    private static final String QUOTES = API + "/quote/QuoteController";
    private static final String SUPPLIERS = API + "/supplier/SupplierController";
    private static final String CANCEL = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/CancelRequestTransition/run";
    private static final String TASKS = "/services/inbox/tasks";
    private static final String INSTANCE = "/services/bpm/bpm-processes/instance/";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: tendering
            description: per-row wait fixture - a request to several suppliers

            entities:
              - name: RequestStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Supplier
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }

              - name: PurchaseRequest
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: subject,  type: string, length: 100 }
                  - { name: answerBy, type: date }
                  - { name: rounds,   type: integer }
                  - { name: state,    type: string, length: 20 }
                  - { name: surveyed, type: string, length: 20 }
                relations:
                  - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }

              - name: Invitation
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: reminded,  type: string, length: 20 }
                  - { name: confirmed, type: string, length: 20 }
                  - { name: lot,       type: string, length: 10 }
                relations:
                  - { name: PurchaseRequest, kind: manyToOne, to: PurchaseRequest, composition: true, required: true }
                  - { name: Supplier,        kind: manyToOne, to: Supplier }

              - name: Quote
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: price, type: integer }
                  - { name: lot,   type: string, length: 10 }
                relations:
                  - { name: PurchaseRequest, kind: manyToOne, to: PurchaseRequest }
                  - { name: Supplier,        kind: manyToOne, to: Supplier }

            processes:
              - name: Tender
                trigger: { onCreate: PurchaseRequest }
                abortOn: { status: 3 }
                steps:
                  - { name: submit, kind: userTask, args: { assignee: buyer, form: SubmitRequest } }
                  - name: quotes
                    kind: wait
                    args:
                      forEach: Invitation
                      onCreate: Quote
                      via: PurchaseRequest
                      match: { Supplier: Supplier }
                      completeWhen: { count: 2 }
                      timeout: { after: PT6S, then: remind }
                      expire: { until: answerBy, then: closed }
                      next: closed
                  - { name: remind, kind: serviceTask, args: { setField: reminded, value: again, next: join } }
                  - { name: closed, kind: serviceTask, args: { delegate: custom.tendering.CountRound, next: decide } }
                  - { name: decide, kind: decision,    args: { if: "quotesResult == 'complete'", then: enough, else: few } }
                  - { name: few,    kind: serviceTask, args: { setField: state, value: few, next: end } }
                  - { name: enough, kind: serviceTask, args: { setField: state, value: enough, next: confirmations } }
                  - name: confirmations
                    kind: wait
                    args:
                      forEach: Invitation
                      onUpdate: Invitation
                      when: ["confirmed == 'yes'", "Supplier != null"]
                      via: PurchaseRequest
                      match: { id: id }
                      completeWhen: all
                      next: done
                  - { name: done, kind: serviceTask, args: { setField: state, value: done, next: end } }

              # The same request, the same rows, the same event and the same step name.
              - name: Survey
                trigger: { onCreate: PurchaseRequest }
                steps:
                  - { name: pause,  kind: wait, args: { after: PT8S, next: quotes } }
                  - { name: quotes, kind: wait, args: { forEach: Invitation, onCreate: Quote, via: PurchaseRequest,
                      when: "price == 1", match: { Supplier: Supplier, lot: lot }, completeWhen: all, next: noted } }
                  - { name: noted,  kind: decision, args: { if: "quotesResult == 'complete'", then: heard, else: end } }
                  - { name: heard,  kind: serviceTask, args: { setField: surveyed, value: heard, next: end } }

            transitions:
              - { name: CancelRequest, forEntity: PurchaseRequest, from: [1], setStatus: 3, label: Cancel }

            forms:
              - { name: SubmitRequest, forEntity: PurchaseRequest, fields: [subject], actions: [submit] }

            permissions:
              - { role: buyer, can: [PurchaseRequest:write, Invitation:write, Quote:write, Supplier:write] }

            seeds:
              - name: request-statuses
                entity: RequestStatus
                rows:
                  - { id: 1, name: Open }
                  - { id: 3, name: Cancelled }
            """;

    /** Counts how often the process goes on after the quotes. */
    private static final String COUNT_ROUND = """
            package custom.tendering;

            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            import gen.tendering.data.purchaserequest.PurchaseRequestEntity;
            import gen.tendering.data.purchaserequest.PurchaseRequestRepository;

            public class CountRound implements JavaDelegate {

                @Override
                public void execute(DelegateExecution execution) {
                    PurchaseRequestRepository requests = new PurchaseRequestRepository();
                    PurchaseRequestEntity request = requests.findById(((Number) execution.getVariable("Id")).intValue());
                    request.Rounds = request.Rounds == null ? 1 : request.Rounds + 1;
                    requests.updateWithoutEvent(request);
                }
            }
            """;

    @LocalServerPort
    private int port;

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
    void a_request_to_several_closes_when_enough_have_answered_or_the_time_is_up() {
        DirigibleTestTenant second = new DirigibleTestTenant("tendering-second");
        createTenants(second);
        waitForTenantProvisioning(second);
        securityUtil.assignAllSystemRolesToUser(second.getUsername(), second.getId());
        write(PROJECT, "custom/tendering/CountRound.java", COUNT_ROUND);
        deploy(PROJECT, INTENT_YAML);

        Drive first = new Drive(DirigibleTestTenant.createDefaultTenant());
        first.everyCase();
        // The rows of the other tenant have the same ids as those of the first.
        Drive other = new Drive(second);
        other.enoughAnswersCloseTheRequestAndEveryInvitationIsConfirmed();
        other.suspendedWithItsTenantItGoesOnWaiting();
    }

    /** The cases, as the people of one tenant. */
    private final class Drive {

        private final DirigibleTestTenant tenant;
        private final List<Integer> suppliers = new ArrayList<>();

        private Drive(DirigibleTestTenant tenant) {
            this.tenant = tenant;
            for (String name : List.of("Acme", "Globex", "Initech", "Uninvited")) {
                suppliers.add(create(SUPPLIERS, "{\"Name\":\"" + name + "\"}"));
            }
        }

        private void everyCase() {
            enoughAnswersCloseTheRequestAndEveryInvitationIsConfirmed();
            answersAtTheSameMomentCloseItOnce();
            anAnswerCountsOnceItHasArrived();
            whenTheTimeIsUpItGoesOnWithWhatItHas();
            pastItsDeadlineItGoesOnWithoutAnybody();
            withoutInvitationsItPassesAtOnce();
            aDeletedInvitationIsNotWaitedFor();
            anEarlyAnswerIsForTheProcessWithoutATaskBefore();
            tooManyInvitationsStopTheStep();
            cancelledItWaitsForNobody();
            deletedItWaitsForNobody();
        }

        private void enoughAnswersCloseTheRequestAndEveryInvitationIsConfirmed() {
            int request = request();
            int acme = invite(request, 0);
            int acmeAgain = invite(request, 0);
            int globex = invite(request, 1);
            invite(request, 2);
            String instance = submit(request);
            // Two invitations of one supplier are one party.
            assertAnswered(instance, "0/3");

            quote(request, 3);
            quote(request, 0);
            assertAnswered(instance, "1/3");
            quote(request, 0);
            // The reminders of the others come beside the waiting; that of the one who answered does not.
            assertInvitation(globex, "Reminded", equalTo("again"));
            assertInvitation(acme, "Reminded", nullValue());
            assertAnswered(instance, "1/3");
            assertRequest(request, "State", nullValue());

            quote(request, 1);
            assertRequest(request, "State", equalTo("enough"));
            quote(request, 2);
            assertRequest(request, "Rounds", equalTo(1));

            List<Integer> invitations = invitations(request);
            assertEquals(4, invitations.size());
            for (int invitation : invitations) {
                assertRequest(request, "State", equalTo("enough"));
                confirm(invitation, request);
            }
            assertRequest(request, "State", equalTo("done"));
            assertInvitation(acmeAgain, "Confirmed", equalTo("yes"));
        }

        /** Over plain HTTP clients: the shared executor sends one request at a time. */
        private void answersAtTheSameMomentCloseItOnce() {
            for (int round = 0; round < 3; round++) {
                int request = request();
                invite(request, 0);
                invite(request, 1);
                String instance = submit(request);
                assertAnswered(instance, "0/2");

                CompletableFuture<Integer> one = quoteNow(request, 0);
                CompletableFuture<Integer> two = quoteNow(request, 1);
                assertEquals(List.of(200, 200), List.of(one.join(), two.join()));

                assertRequest(request, "State", equalTo("enough"));
                assertRequest(request, "Rounds", equalTo(1));
            }
        }

        private CompletableFuture<Integer> quoteNow(int request, int supplier) {
            String credentials = Base64.getEncoder()
                                       .encodeToString("admin:admin".getBytes(StandardCharsets.UTF_8));
            HttpRequest post = HttpRequest.newBuilder(URI.create("http://localhost:" + port + QUOTES))
                                          .header("Authorization", "Basic " + credentials)
                                          .header("Content-Type", "application/json")
                                          .POST(HttpRequest.BodyPublishers.ofString(quoteOf(request, supplier, "A")))
                                          .build();
            return HttpClient.newHttpClient()
                             .sendAsync(post, HttpResponse.BodyHandlers.discarding())
                             .thenApply(HttpResponse::statusCode);
        }

        private void anAnswerCountsOnceItHasArrived() {
            int request = request();
            invite(request, 0);
            invite(request, 1);
            String instance = submit(request);
            int quote = quote(request, 0);
            assertAnswered(instance, "1/2");

            // Neither the record nor whom it names is read again.
            as(() -> given().contentType("application/json")
                            .body("{\"Id\":" + quote + ",\"PurchaseRequest\":" + request + ",\"Supplier\":" + suppliers.get(3)
                                    + ",\"Price\":9}")
                            .when()
                            .put(QUOTES + "/" + quote)
                            .then()
                            .statusCode(200));
            delete(QUOTES, quote);
            assertAnswered(instance, "1/2");

            quote(request, 1);
            assertRequest(request, "State", equalTo("enough"));
        }

        private void whenTheTimeIsUpItGoesOnWithWhatItHas() {
            int request = request();
            invite(request, 0);
            invite(request, 1);
            String instance = submit(request);
            quote(request, 0);
            assertAnswered(instance, "1/2");

            expireNow(instance);
            assertRequest(request, "State", equalTo("few"));
            quote(request, 1);
            assertEnded(instance);
            assertRequest(request, "Rounds", equalTo(1));
        }

        private void expireNow(String instance) {
            Job deadline = processEngine.getManagementService()
                                        .createTimerJobQuery()
                                        .processInstanceId(instance)
                                        .elementId("quotesExpire")
                                        .singleResult();
            assertNotNull(deadline, "the step has no deadline");
            processEngine.getManagementService()
                         .moveTimerToExecutableJob(deadline.getId());
        }

        private void pastItsDeadlineItGoesOnWithoutAnybody() {
            int request = create(REQUESTS, "{\"Subject\":\"chairs\",\"AnswerBy\":\"2020-01-01\"}");
            invite(request, 0);
            submit(request);

            assertRequest(request, "State", equalTo("few"));
        }

        private void withoutInvitationsItPassesAtOnce() {
            int request = request();
            submit(request);

            assertRequest(request, "State", equalTo("few"));
            assertRequest(request, "Rounds", equalTo(1));
        }

        private void aDeletedInvitationIsNotWaitedFor() {
            int request = request();
            invite(request, 0);
            int gone = invite(request, 1);
            int last = invite(request, 2);
            String instance = submit(request);
            quote(request, 0);
            assertAnswered(instance, "1/3");

            delete(INVITATIONS, gone);
            quote(request, 1);
            // Three were asked: one has answered, one never will.
            assertAnswered(instance, "1/3");
            assertRequest(request, "State", nullValue());

            // The last one open, deleted while an operator has suspended the instance: once it is resumed,
            // nobody is left to answer.
            processEngine.getRuntimeService()
                         .suspendProcessInstanceById(instance);
            delete(INVITATIONS, last);
            await().atMost(Duration.ofSeconds(TIMEOUT_SECONDS))
                   .until(() -> processEngine.getManagementService()
                                             .createSuspendedJobQuery()
                                             .processInstanceId(instance)
                                             .handlerType("dirigible-row-withdrawal")
                                             .count() == 1);
            assertRequest(request, "State", nullValue());
            processEngine.getRuntimeService()
                         .activateProcessInstanceById(instance);
            assertRequest(request, "State", equalTo("few"));
            assertRequest(request, "Rounds", equalTo(1));
        }

        /**
         * Completing a task drops what arrived before it, as for an ordinary wait: the buyer has seen it.
         */
        private void anEarlyAnswerIsForTheProcessWithoutATaskBefore() {
            int request = request();
            invite(request, 0);
            invite(request, 1);
            quote(request, 0);
            String survey = instanceOf(request, "Survey");
            String tender = submit(request);
            assertAnswered(tender, "0/2");
            assertAnswered(survey, "1/2");

            // The survey asks for the lot as well: one for another lot is no answer to it.
            create(QUOTES, quoteOf(request, 1, "B"));
            assertAnswered(tender, "1/2");
            assertAnswered(survey, "1/2");
            quote(request, 1);
            assertRequest(request, "Surveyed", equalTo("heard"));
            assertAnswered(tender, "1/2");
            quote(request, 0);
            assertRequest(request, "State", equalTo("enough"));
        }

        private void tooManyInvitationsStopTheStep() {
            int request = request();
            invite(request, 0);
            invite(request, 1);
            DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.setIntValue(1);
            String instance = submit(request);
            as(() -> given().when()
                            .get(INSTANCE + instance + "/jobs")
                            .then()
                            .statusCode(200)
                            .body("size()", equalTo(1))
                            .body("[0].exceptionMessage", containsString(DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.getKey())));

            DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.setIntValue(500);
            restAssuredExecutor.execute(tenant, () -> given().contentType("application/json")
                                                             .body("{\"action\":\"RETRY\"}")
                                                             .when()
                                                             .post(INSTANCE + instance)
                                                             .then()
                                                             .statusCode(200));
            assertAnswered(instance, "0/2");
        }

        private void cancelledItWaitsForNobody() {
            int request = request();
            invite(request, 0);
            String instance = submit(request);
            assertAnswered(instance, "0/1");
            as(() -> given().contentType("application/json")
                            .body("{\"id\":" + request + "}")
                            .when()
                            .post(CANCEL)
                            .then()
                            .statusCode(200));

            assertEnded(instance);
            quote(request, 0);
            assertRequest(request, "Rounds", nullValue());
        }

        private void deletedItWaitsForNobody() {
            int request = request();
            invite(request, 0);
            String instance = submit(request);
            assertAnswered(instance, "0/1");
            delete(REQUESTS, request);

            assertEnded(instance);
        }

        private void suspendedWithItsTenantItGoesOnWaiting() {
            int request = request();
            invite(request, 0);
            invite(request, 1);
            String instance = submit(request);
            quote(request, 0);
            assertAnswered(instance, "1/2");

            changeStatus(TenantStatus.SUSPENDED);
            processes().suspend(tenant.getId());
            assertEquals(List.of(), processEngine.getRuntimeService()
                                                 .createProcessInstanceQuery()
                                                 .processInstanceTenantId(tenant.getId())
                                                 .active()
                                                 .list());
            processes().resume(tenant.getId());
            changeStatus(TenantStatus.PROVISIONED);

            assertAnswered(instance, "1/2");
            quote(request, 1);
            assertRequest(request, "State", equalTo("enough"));
            assertRequest(request, "Rounds", equalTo(1));
        }

        private void changeStatus(TenantStatus status) {
            Tenant changed = tenantService.findById(tenant.getId())
                                          .orElseThrow();
            changed.setStatus(status);
            tenantService.save(changed);
        }

        private int request() {
            return create(REQUESTS, "{\"Subject\":\"chairs\"}");
        }

        private int invite(int request, int supplier) {
            return create(INVITATIONS, "{\"PurchaseRequest\":" + request + ",\"Supplier\":" + suppliers.get(supplier) + ",\"Lot\":\"A\"}");
        }

        private int quote(int request, int supplier) {
            return create(QUOTES, quoteOf(request, supplier, "A"));
        }

        private String quoteOf(int request, int supplier, String lot) {
            return "{\"PurchaseRequest\":" + request + ",\"Supplier\":" + suppliers.get(supplier) + ",\"Price\":1,\"Lot\":\"" + lot + "\"}";
        }

        private List<Integer> invitations(int request) {
            AtomicReference<List<Integer>> ids = new AtomicReference<>();
            as(() -> ids.set(given().when()
                                    .get(INVITATIONS + "?$limit=1000")
                                    .then()
                                    .statusCode(200)
                                    .extract()
                                    .path("findAll { it.PurchaseRequest == " + request + " }.Id")));
            return ids.get();
        }

        private void confirm(int invitation, int request) {
            AtomicReference<Map<String, Object>> row = new AtomicReference<>();
            as(() -> row.set(given().when()
                                    .get(INVITATIONS + "/" + invitation)
                                    .then()
                                    .statusCode(200)
                                    .extract()
                                    .path("$")));
            row.get()
               .put("Confirmed", "yes");
            as(() -> given().contentType("application/json")
                            .body(row.get())
                            .when()
                            .put(INVITATIONS + "/" + invitation)
                            .then()
                            .statusCode(200));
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

        private void assertRequest(int request, String property, Matcher<?> value) {
            assertProperty(REQUESTS, request, property, value);
        }

        private void assertInvitation(int invitation, String property, Matcher<?> value) {
            assertProperty(INVITATIONS, invitation, property, value);
        }

        private void assertProperty(String controller, int id, String property, Matcher<?> value) {
            as(() -> given().when()
                            .get(controller + "/" + id)
                            .then()
                            .statusCode(200)
                            .body(property, value));
        }

        /** What the process page shows on the step. */
        private void assertAnswered(String instance, String answeredOfAsked) {
            as(() -> {
                Map<String, Object> answers = given().when()
                                                     .get(INSTANCE + instance + "/active")
                                                     .then()
                                                     .statusCode(200)
                                                     .extract()
                                                     .path("quotesAnswer");
                assertNotNull(answers, "instance [" + instance + "] does not wait for quotes");
                assertEquals(answeredOfAsked, answers.get("answered") + "/" + answers.get("asked"));
            });
        }

        /** Submits the request and answers with the instance that asks for the quotes. */
        private String submit(int request) {
            AtomicReference<Map<String, Object>> submit = new AtomicReference<>();
            as(() -> {
                Map<String, Object> task = given().when()
                                                  .get(TASKS + "?type=groups&limit=1000")
                                                  .then()
                                                  .statusCode(200)
                                                  .extract()
                                                  .path("find { it.processInstanceBusinessKey == '" + request
                                                          + "' && it.name == 'Submit' }");
                assertNotNull(task, "no task for request [" + request + "] in tenant [" + tenant.getName() + "] yet");
                submit.set(task);
            });
            restAssuredExecutor.execute(tenant, () -> given().contentType("application/json")
                                                             .body("{\"action\":\"COMPLETE\",\"data\":{\"action\":\"submit\"}}")
                                                             .when()
                                                             .post(TASKS + "/" + submit.get()
                                                                                       .get("id"))
                                                             .then()
                                                             .statusCode(200));
            return String.valueOf(submit.get()
                                        .get("processInstanceId"));
        }

        private String instanceOf(int request, String process) {
            return processEngine.getRuntimeService()
                                .createProcessInstanceQuery()
                                .processInstanceTenantId(tenant.getId())
                                .processDefinitionKey(process)
                                .processInstanceBusinessKey(String.valueOf(request))
                                .singleResult()
                                .getId();
        }

        private void assertEnded(String instance) {
            as(() -> assertEquals(0, processEngine.getRuntimeService()
                                                  .createProcessInstanceQuery()
                                                  .processInstanceId(instance)
                                                  .count(),
                    "instance [" + instance + "] is still running"));
        }

        private void as(Runnable request) {
            restAssuredExecutor.execute(tenant, request::run, TIMEOUT_SECONDS);
        }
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
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(projectPath(PROJECT))) {
            repository.removeCollection(projectPath(PROJECT));
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
