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
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.components.base.logging.JdbcErrorLogFilter;
import org.eclipse.dirigible.components.base.tenant.DefaultTenant;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantMemberEvent;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.member.TenantMemberClassConsumer;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.sdk.security.TenantMember;
import org.eclipse.dirigible.sdk.security.TenantMemberHandler;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.logging.LogsAsserter;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

import ch.qos.logback.classic.Level;
import io.restassured.http.ContentType;

/**
 * dirigible #9180: an identity entity declaring {@code members:} keeps exactly one record per
 * member of the tenant. The generated handler is compiled and run here: a sign-in and a users
 * snapshot make the record (once, however often they arrive, and once when two first sign-ins
 * race), an existing record is adopted and never overwritten, a removed member's record is kept and
 * marked, and an erasure blanks it.
 */
class IntentMembersIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "member-staff";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String EMPLOYEES = "/services/java/" + PROJECT + "/gen/memberstaff/api/employee/EmployeeController";
    private static final String HANDLER = "gen.events.memberstaff.EmployeeMembers";

    private static final String INTENT = """
            name: memberstaff
            description: one employee per member of the tenant

            entities:
              - name: Employee
                identity: username
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: username, type: string,  required: true, unique: true, length: 200 }
                  - { name: name,     type: string,  required: true, length: 200 }
                  - { name: email,    type: string,  length: 200 }
                  - { name: active,   type: boolean, defaultValue: "true" }
                members:
                  create: [signIn, snapshot]
                  set: { email: "{email}", name: "{name|email}" }
                  removed: { set: { active: false } }
                  forget: { set: { username: "{erased}", name: "{erased}", email: null } }
            """;

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;
    @Autowired
    private ApplicationEventPublisher events;
    @Autowired
    private ComponentContainer componentContainer;
    @Autowired
    private TenantMemberClassConsumer members;
    @Autowired
    private TenantContext tenantContext;
    @Autowired
    @DefaultTenant
    private Tenant defaultTenant;

    /** The logger Hibernate reports a failed statement on, with the driver's message (#9198). */
    private static final String HIBERNATE_JDBC_ERROR_LOGGER = "org.hibernate.orm.jdbc.error";

    private LogsAsserter consumerLog;
    private LogsAsserter hibernateJdbcErrorLog;
    private LogsAsserter jdbcErrorLog;

    @BeforeEach
    void publishTheApplication() {
        consumerLog = new LogsAsserter(TenantMemberClassConsumer.class, Level.WARN);
        hibernateJdbcErrorLog = new LogsAsserter(HIBERNATE_JDBC_ERROR_LOGGER, Level.DEBUG);
        jdbcErrorLog = new LogsAsserter(JdbcErrorLogFilter.class, Level.WARN);
        write(PROJECT_PATH + "/app.intent", INTENT);
        generate();
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
        Awaitility.await()
                  .pollInterval(1, TimeUnit.SECONDS)
                  .atMost(90, TimeUnit.SECONDS)
                  .until(() -> componentContainer.instanceOfClassName(HANDLER)
                                                 .isPresent());
        // the entity's REST surface answers once its table exists
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EMPLOYEES)
                                                 .then()
                                                 .statusCode(200),
                90);
    }

    @Test
    void aMemberHasExactlyOneRecordAndAnExistingOneIsAdopted() {
        // a first sign-in makes the record, with the name claim
        signal(TenantMemberEvent.Kind.SIGN_IN, "ann@example.com", "Ann Smith");
        assertEmployees("ann@example.com", 1);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EMPLOYEES)
                                                 .then()
                                                 .body("findAll { it.Username == 'ann@example.com' }.Name", contains("Ann Smith"))
                                                 .body("findAll { it.Username == 'ann@example.com' }.Email", contains("ann@example.com"))
                                                 .body("findAll { it.Username == 'ann@example.com' }.Active", contains(true)));

        // a second sign-in under another name and a repeated snapshot make no second record and change
        // nothing
        signal(TenantMemberEvent.Kind.SIGN_IN, "ann@example.com", "Annie");
        signal(TenantMemberEvent.Kind.SNAPSHOT, "ann@example.com", null);
        signal(TenantMemberEvent.Kind.SNAPSHOT, "ann@example.com", null);
        // a marker signal after them: once it is in, they have all been handled (one worker, in order)
        signal(TenantMemberEvent.Kind.SNAPSHOT, "marker@example.com", null);
        assertEmployees("marker@example.com", 1);
        assertEmployees("ann@example.com", 1);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EMPLOYEES)
                                                 .then()
                                                 .body("findAll { it.Username == 'ann@example.com' }.Name", contains("Ann Smith")));

        // a record typed by hand, in another letter case, is the member's: adopted, never overwritten
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("Username", "Bob@Example.com", "Name", "Robert"))
                                                 .when()
                                                 .post(EMPLOYEES)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        signal(TenantMemberEvent.Kind.SNAPSHOT, "bob@example.com", null);
        signal(TenantMemberEvent.Kind.SIGN_IN, "bob@example.com", "Bobby");
        signal(TenantMemberEvent.Kind.SNAPSHOT, "marker2@example.com", null);
        assertEmployees("marker2@example.com", 1);
        assertEmployees("bob@example.com", 1);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EMPLOYEES)
                                                 .then()
                                                 .body("findAll { it.Username == 'bob@example.com' }.Name", contains("Robert"))
                                                 .body("findAll { it.Username == 'bob@example.com' }.Email", contains(nullValue())));
        assertNothingLogged();
    }

    @Test
    void twoFirstSignInsAtOnceMakeOneRecord() throws Exception {
        TenantMemberHandler handler = (TenantMemberHandler) componentContainer.instanceOfClassName(HANDLER)
                                                                              .orElseThrow();
        int racers = 8;
        CyclicBarrier start = new CyclicBarrier(racers);
        ExecutorService pool = Executors.newFixedThreadPool(racers);
        try {
            List<Future<Object>> runs = new ArrayList<>();
            for (int i = 0; i < racers; i++) {
                runs.add(pool.submit(() -> {
                    // as the platform runs a handler: on the client class loader, in the member's tenant
                    Thread.currentThread()
                          .setContextClassLoader(handler.getClass()
                                                        .getClassLoader());
                    start.await();
                    return tenantContext.execute(defaultTenant.getId(), () -> {
                        handler.onMember(new TenantMember(TenantMember.Signal.SIGN_IN, "carl@example.com", "Carl"));
                        return null;
                    });
                }));
            }
            for (Future<Object> run : runs) {
                run.get(60, TimeUnit.SECONDS); // none of them fails: the loser adopts the winner's record
            }
        } finally {
            pool.shutdownNow();
        }
        assertEmployees("carl@example.com", 1);
        assertNotInTheJdbcErrorLog("carl@example.com");
    }

    /**
     * dirigible #9198: a write the unique key refuses is answered 409 and reported in the log with the
     * key it collided with - and without the refused value, a member's e-mail, which Hibernate's JDBC
     * error logger used to write there before anything could catch the failure.
     */
    @Test
    void aRefusedUsernameNeverReachesTheLog() {
        Map<String, String> employee = Map.of("Username", "eve@example.com", "Name", "Eve");
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(employee)
                                                 .when()
                                                 .post(EMPLOYEES)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(employee)
                                                 .when()
                                                 .post(EMPLOYEES)
                                                 .then()
                                                 .statusCode(409));

        assertEmployees("eve@example.com", 1);
        assertTrue(jdbcErrorLog.containsMessage("SQLState [23505]: integrity constraint violation [", Level.WARN),
                "the violation is reported, with its constraint: " + jdbcErrorLog.getLoggedMessages());
        assertNotInTheJdbcErrorLog("eve@example.com");
    }

    @Test
    void aRemovedMembersRecordIsKeptAndAnErasureBlanksIt() {
        signal(TenantMemberEvent.Kind.SNAPSHOT, "dora@example.com", null);
        assertEmployees("dora@example.com", 1);

        signal(TenantMemberEvent.Kind.REMOVED, "dora@example.com", null);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EMPLOYEES)
                                                 .then()
                                                 .body("findAll { it.Username == 'dora@example.com' }.Active", contains(false)),
                60);
        AtomicReference<Integer> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().when()
                                                        .get(EMPLOYEES)
                                                        .then()
                                                        .extract()
                                                        .jsonPath()
                                                        .getInt("find { it.Username == 'dora@example.com' }.Id")));
        int before = count();

        // the erasure, as the provisioning API runs it; twice, as it may be repeated
        members.forget(defaultTenant.getId(), "dora@example.com");
        members.forget(defaultTenant.getId(), "dora@example.com");

        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EMPLOYEES)
                                                 .then()
                                                 .body("findAll { it.Username == 'dora@example.com' }", hasSize(0))
                                                 .body("findAll { it.Id == " + id.get() + " }.Username", contains("erased-" + id.get()))
                                                 .body("findAll { it.Id == " + id.get() + " }.Name", contains("erased-" + id.get()))
                                                 .body("findAll { it.Id == " + id.get() + " }.Email", contains(nullValue())));
        assertEquals(before, count(), "an erasure blanks the record, it never deletes one");
        assertNothingLogged();
    }

    private void signal(TenantMemberEvent.Kind kind, String email, String name) {
        events.publishEvent(new TenantMemberEvent(kind, defaultTenant.getId(), email, name));
    }

    private void assertEmployees(String username, int expected) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EMPLOYEES)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Username == '" + username + "' }", hasSize(expected)),
                60);
    }

    private int count() {
        AtomicReference<Integer> size = new AtomicReference<>();
        restAssuredExecutor.execute(() -> size.set(given().when()
                                                          .get(EMPLOYEES)
                                                          .then()
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("$")
                                                          .size()));
        return size.get();
    }

    private void assertNotInTheJdbcErrorLog(String refused) {
        for (Level level : List.of(Level.ERROR, Level.WARN, Level.INFO, Level.DEBUG)) {
            assertFalse(hibernateJdbcErrorLog.containsMessage(refused, level), "Hibernate logged the refused value at " + level);
            assertFalse(jdbcErrorLog.containsMessage(refused, level), "the refused value was logged at " + level);
        }
    }

    private void assertNothingLogged() {
        assertTrue(consumerLog.getLoggedMessages()
                              .isEmpty(),
                "a handler failed: " + consumerLog.getLoggedMessages());
        assertFalse(consumerLog.getLoggedMessages()
                               .toString()
                               .contains("@example.com"));
    }

    private void generate() {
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

    private void write(String path, String content) {
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(content.getBytes(StandardCharsets.UTF_8));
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
    }
}
