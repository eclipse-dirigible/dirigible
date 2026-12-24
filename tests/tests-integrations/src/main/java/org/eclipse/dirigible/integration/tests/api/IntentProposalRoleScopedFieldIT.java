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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.dirigible.components.base.callable.CallableNoResultAndNoException;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;

/**
 * A proposal of an assistant is written as its person reviewed it, or not at all. A tool may carry
 * a field only some roles may write ({@code visibleTo:}): confirmed by a person holding none of
 * them, a proposal with a value for that field is refused in the person's language, naming the
 * field, and nothing of it is written - the record keeps every value and the proposal keeps
 * waiting. The same person's proposal without that value is written, and so is the whole proposal
 * of a person who holds the role.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentProposalRoleScopedFieldIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "scopeddesk";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String CUSTOMERS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/customer/CustomerController";
    private static final String MCP = "/services/mcp/" + PROJECT;
    private static final String PROPOSALS = "/services/security/mcp/proposals";
    private static final String CALLS = "/services/security/mcp/administration/calls";
    private static final String GENERATE =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String PASSWORD = "scoped-proposals-it-password";
    private static final String CLERK = "customer-clerk";
    private static final String FINANCE = "finance-holder";
    private static final String RATING_LABEL = "Buyer's rating, internal";
    private static final String REFUSAL_KEY = ".checks.fieldProposalNotAllowed";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: scopeddesk
            description: customers whose rating only finance may write

            entities:
              - name: Customer
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: name,   type: string, required: true, length: 80 }
                  - { name: city,   type: string, length: 80 }
                  - { name: rating, type: string, length: 20, label: "Buyer's rating, internal", visibleTo: [Finance] }

            permissions:
              - { role: Finance, description: Rates the customers, can: [Customer:write], additive: true }

            tools:
              - name: open_customer
                description: Opens a customer.
                create: Customer
                fields: [name, city, rating]
              - name: change_customer
                description: Changes the city or the rating of a customer.
                update: Customer
                fields: [city, rating]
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
    private McpTenantAccessService assistantAccess;

    @Autowired
    private SecurityUtil securityUtil;

    @BeforeEach
    void turnAssistantAccessOn() {
        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                true, List.of(), "mcp-it");
    }

    @Test
    void a_proposal_its_person_may_not_write_in_full_is_refused_and_nothing_of_it_is_written() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location.startsWith('/" + PROJECT + "/') }", empty()));
        securityUtil.createUserInDefaultTenant(CLERK, PASSWORD, PROJECT + ".Customer.CustomerFullAccess");
        securityUtil.createUserInDefaultTenant(FINANCE, PASSWORD, "Finance");

        // written by the role that may write the rating, so it is stored
        AtomicInteger created = new AtomicInteger();
        asPersonOnce(FINANCE, () -> created.set(given().contentType("application/json")
                                                       .body("{\"Name\":\"Ада & Co\",\"City\":\"Sofia\",\"Rating\":\"A\"}")
                                                       .when()
                                                       .post(CUSTOMERS)
                                                       .then()
                                                       .statusCode(200)
                                                       .extract()
                                                       .path("Id")));
        int customer = created.get();

        // --- an update carrying the rating, confirmed by a person who may write the customer but not its
        // rating
        McpSyncClient clerkAssistant = assistant(CLERK);
        long both = idOf(clerkAssistant.tool("change_customer")
                                       .arguments(Map.of("id", customer, "City", "Plovdiv", "Rating", "AAA"))
                                       .call());
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + both + "/confirm")
                                         .then()
                                         .statusCode(409)
                                         .body("messageKey", endsWith(REFUSAL_KEY))
                                         .body("field", equalTo("Rating"))
                                         .body("message", containsString("'" + RATING_LABEL + "'"))
                                         .body("message", containsString("nothing of it was written")));
        // nothing of it was written: not the city either
        assertCustomer(customer, "Sofia", "A");
        // it keeps waiting, and is refused again in the language of the person who asks
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS)
                                     .then()
                                     .statusCode(200)
                                     .body("id", hasItem((int) both)));
        asPersonOnce(CLERK, () -> given().header("Accept-Language", "bg")
                                         .when()
                                         .post(PROPOSALS + "/" + both + "/confirm")
                                         .then()
                                         .statusCode(409)
                                         .body("messageKey", endsWith(REFUSAL_KEY))
                                         .body("message", startsWith("Това предложение задава")));
        assertCustomer(customer, "Sofia", "A");
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + both + "/dismiss")
                                         .then()
                                         .statusCode(204));

        // refused twice within a minute, it is on the record of calls once
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(CALLS + "?person=" + CLERK)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("calls.findAll { it.proposalId == " + both + " }.outcome",
                                                         equalTo(List.of("DISMISSED", "REFUSED", "PROPOSED"))),
                "admin", "admin", TIMEOUT_SECONDS);

        // --- the same person's proposal without the rating is written, and the rating is kept
        long cityOnly = idOf(clerkAssistant.tool("change_customer")
                                           .arguments(Map.of("id", customer, "City", "Plovdiv"))
                                           .call());
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + cityOnly + "/confirm")
                                         .then()
                                         .statusCode(200));
        assertCustomer(customer, "Plovdiv", "A");

        // --- a create carrying the rating is refused as a whole too: no customer is made without it
        long opening = idOf(clerkAssistant.tool("open_customer")
                                          .arguments(Map.of("Name", "Borealis", "City", "Varna", "Rating", "B"))
                                          .call());
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + opening + "/confirm")
                                         .then()
                                         .statusCode(409)
                                         .body("messageKey", endsWith(REFUSAL_KEY))
                                         .body("field", equalTo("Rating")));
        assertThat(customerCount()).isEqualTo(1);

        // --- a person who holds the role confirms the whole proposal
        long rated = idOf(assistant(FINANCE).tool("change_customer")
                                            .arguments(Map.of("id", customer, "City", "Burgas", "Rating", "AAA"))
                                            .call());
        asPersonOnce(FINANCE, () -> given().when()
                                           .post(PROPOSALS + "/" + rated + "/confirm")
                                           .then()
                                           .statusCode(200));
        assertCustomer(customer, "Burgas", "AAA");

        assertThat(generated("gen/" + PROJECT + "/api/customer/CustomerController.java")).contains("FieldRefusals.proposalNotAllowed(");
    }

    /** The customer as the person who may read every field of it reads it. */
    private void assertCustomer(int id, String city, String rating) {
        asPerson(FINANCE, () -> given().when()
                                       .get(CUSTOMERS + "/" + id)
                                       .then()
                                       .statusCode(200)
                                       .body("Name", equalTo("Ада & Co"))
                                       .body("City", equalTo(city))
                                       .body("Rating", equalTo(rating)));
    }

    private int customerCount() {
        AtomicInteger count = new AtomicInteger();
        asPerson(FINANCE, () -> count.set(given().when()
                                                 .get(CUSTOMERS)
                                                 .then()
                                                 .statusCode(200)
                                                 .extract()
                                                 .jsonPath()
                                                 .getList("$")
                                                 .size()));
        return count.get();
    }

    /**
     * A request of a signed-in person that only reads, retried until the application answers as
     * expected.
     */
    private void asPerson(String user, CallableNoResultAndNoException request) {
        restAssuredExecutor.execute(request, user, PASSWORD, TIMEOUT_SECONDS);
    }

    /** A request of a signed-in person that decides or writes something, made exactly once. */
    private void asPersonOnce(String user, CallableNoResultAndNoException request) {
        restAssuredExecutor.execute(request, user, PASSWORD);
    }

    @SuppressWarnings("unchecked")
    private static long idOf(CallToolResult proposed) {
        assertThat(proposed.isError()).as(textOf(proposed))
                                      .isNotEqualTo(Boolean.TRUE);
        return ((Number) ((Map<String, Object>) proposed.structuredContent()).get("proposalId")).longValue();
    }

    private static String textOf(CallToolResult result) {
        return result.content()
                     .stream()
                     .filter(TextContent.class::isInstance)
                     .map(content -> ((TextContent) content).text())
                     .reduce("", String::concat);
    }

    private McpSyncClient assistant(String user) {
        String basic = "Basic " + Base64.getEncoder()
                                        .encodeToString((user + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:" + port + MCP)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", basic)))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    private String generated(String relativePath) {
        IResource resource = repository.getResource(PROJECT_PATH + "/" + relativePath);
        assertThat(resource.exists()).as(relativePath)
                                     .isTrue();
        return new String(resource.getContent(), StandardCharsets.UTF_8);
    }

    private void generateProject() {
        writeProjectFile("app.intent", INTENT_YAML);
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post(GENERATE)
                                                          .then()
                                                          .statusCode(200)
                                                          .body("warnings", not(hasItem(containsString("no generation stage claims it"))))
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        assertThat(plan.get()).isNotEmpty();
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
