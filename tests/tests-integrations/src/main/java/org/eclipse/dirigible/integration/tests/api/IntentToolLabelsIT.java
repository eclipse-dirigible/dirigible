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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.components.security.service.RoleService;
import org.eclipse.dirigible.components.tenants.service.UserService;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCounter;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCountingDriver;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import io.modelcontextprotocol.json.schema.JsonSchemaValidator.ValidationResponse;
import io.modelcontextprotocol.json.schema.jackson3.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;

/**
 * A read and a search tool answer the label of a to-one relation next to its id (dirigible #9558):
 * in the caller's language, of a record of this model and of another one, in one query for a whole
 * page - and never what the caller may not read, or what the model keeps out of tools.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentToolLabelsIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String OWNER = "label-places";
    private static final String PROJECT = "labeldesk";
    private static final String TICKETS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/ticket/TicketController";
    private static final String PASSWORD = "intent-tool-labels-it-password";
    private static final String ADMIN = "admin";
    private static final String CLERK = "label-clerk";
    private static final String TICKETS_ONLY = "label-tickets-only";
    private static final String VAULT_LABEL = "Vault-under-the-stairs";
    private static final long TIMEOUT_SECONDS = 90;

    /** The model the relations of the other one point at. Its project is not named as the model. */
    private static final String OWNER_YAML = """
            name: places
            description: the places a ticket is about, in two languages
            languages: [en, bg]

            entities:
              - name: Country
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Vault
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80, tools: false }

            seeds:
              - name: countries
                entity: Country
                rows:
                  - { id: 1, name: "Korea, Republic of" }
                  - { id: 2, name: "Côte d'Ivoire" }
              - name: countries-bg
                entity: Country
                language: bg
                rows:
                  - { id: 1, name: "Корея" }
              - name: vaults
                entity: Vault
                rows:
                  - { id: 1, name: "%s" }
            """.formatted(VAULT_LABEL);

    private static final String INTENT_YAML = """
            name: labeldesk
            description: tickets offered to assistants with what they point at by name
            languages: [en, bg]

            uses:
              - { model: places, project: label-places }

            entities:
              - name: Category
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Agent
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80, visibleTo: [Dispatch] }
              - name: Informer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80, tools: false }
              - name: Ticket
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, required: true, length: 80 }
                relations:
                  - { name: category, kind: manyToOne, to: Category }
                  - { name: agent,    kind: manyToOne, to: Agent }
                  - { name: informer, kind: manyToOne, to: Informer }
                  - { name: country,  kind: manyToOne, to: Country, model: places }
                  - { name: vault,    kind: manyToOne, to: Vault, model: places }

            seeds:
              - name: categories
                entity: Category
                rows:
                  - { id: 1, name: Water }
                  - { id: 2, name: Power }
              - name: categories-bg
                entity: Category
                language: bg
                rows:
                  - { id: 1, name: "Вода" }
              - name: agents
                entity: Agent
                rows:
                  - { id: 1, name: Agent_One }
              - name: informers
                entity: Informer
                rows:
                  - { id: 1, name: Informer-One }

            permissions:
              - { role: Dispatch, description: Sees who a ticket is given to, can: [Agent:write], additive: true }

            tools:
              - { name: ticket, description: Reads one ticket by its id., read: Ticket }
              - name: find_tickets
                description: Finds tickets by their category.
                search: Ticket
                by: [category]
                fields: [id, title, category, agent, country]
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

    @Autowired
    private RoleService roleService;

    @Autowired
    private UserService userService;

    @Autowired
    private MockMvc mvc;

    /** Set before the context starts: every statement on the DefaultDB goes through it. */
    @BeforeAll
    static void countStatements() {
        Configuration.set("DIRIGIBLE_DATASOURCE_DEFAULT_DRIVER", StatementCountingDriver.class.getName());
    }

    @BeforeEach
    void turnAssistantAccessOn() {
        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                true, List.of(), "mcp-it");
    }

    @Test
    void a_relation_is_answered_with_the_label_the_caller_may_read() throws Exception {
        generate(OWNER, OWNER_YAML);
        generate(PROJECT, INTENT_YAML);
        publish(OWNER);
        publish(PROJECT);
        synchronizationProcessor.forceProcessSynchronizers();
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location.startsWith('/" + PROJECT + "/') }", empty()));

        userService.assignUserRoles(securityUtil.createUserInDefaultTenant(CLERK, PASSWORD),
                roleService.findByName(PROJECT + ".Ticket.TicketReadOnly"), roleService.findByName(PROJECT + ".Category.CategoryReadOnly"),
                roleService.findByName(PROJECT + ".Agent.AgentReadOnly"), roleService.findByName(OWNER + ".Country.CountryReadOnly"));
        securityUtil.createUserInDefaultTenant(TICKETS_ONLY, PASSWORD, PROJECT + ".Ticket.TicketReadOnly");

        int full = createTicket("Leak", "\"Category\":1,\"Agent\":1,\"Informer\":1,\"Country\":1,\"Vault\":1");
        int bare = createTicket("Nothing chosen", null);

        // both schemas say it: a label next to each relation, but not of what is kept out of tools, in this
        // model or in the other one
        McpSyncClient admin = assistant(ADMIN, ADMIN, "en");
        Map<String, Object> readSchema = tool(admin, "ticket").outputSchema();
        assertThat(properties(readSchema)).containsOnlyKeys("Id", "Title", "Category", "CategoryLabel", "Agent", "AgentLabel", "Informer",
                "Country", "CountryLabel", "Vault");
        assertThat(properties(readSchema).get("CategoryLabel")
                                         .get("description")).asString()
                                                             .startsWith("The label of: ");
        assertThat(itemProperties(tool(admin, "find_tickets").outputSchema())).containsOnlyKeys("Id", "Title", "Category", "CategoryLabel",
                "Agent", "AgentLabel", "Country", "CountryLabel");

        // the read
        CallToolResult answer = read(admin, full);
        assertThat(structured(answer)).containsEntry("Category", 1)
                                      .containsEntry("CategoryLabel", "Water")
                                      .containsEntry("Country", 1)
                                      .containsEntry("CountryLabel", "Korea, Republic of")
                                      .containsEntry("Informer", 1)
                                      .containsEntry("Vault", 1);
        assertThat(textOf(answer)).doesNotContain("Informer-One")
                                  .doesNotContain(VAULT_LABEL);
        ValidationResponse conforms = new DefaultJsonSchemaValidator().validate(readSchema, answer.structuredContent());
        assertThat(conforms.valid()).as(conforms.errorMessage())
                                    .isTrue();
        // a relation left empty has neither
        assertThat(structured(read(admin, bare))).containsEntry("Category", null)
                                                 .containsEntry("CategoryLabel", null)
                                                 .containsEntry("CountryLabel", null);

        // the search
        createTicket("Outage", "\"Category\":2,\"Country\":2");
        assertThat(rows(admin, Map.of()))
                                         .extracting(row -> row.get("Title"), row -> row.get("CategoryLabel"),
                                                 row -> row.get("CountryLabel"))
                                         .containsExactly(org.assertj.core.groups.Tuple.tuple("Leak", "Water", "Korea, Republic of"),
                                                 org.assertj.core.groups.Tuple.tuple("Nothing chosen", null, null),
                                                 org.assertj.core.groups.Tuple.tuple("Outage", "Power", "Côte d'Ivoire"));

        // in the caller's language, and in the base one where there is no translation
        McpSyncClient bulgarian = assistant(ADMIN, ADMIN, "bg");
        assertThat(structured(read(bulgarian, full))).containsEntry("CategoryLabel", "Вода")
                                                     .containsEntry("CountryLabel", "Корея");
        assertThat(rows(bulgarian, Map.of("Category", 2))).singleElement()
                                                          .satisfies(row -> assertThat(row).containsEntry("CategoryLabel", "Power"));

        // a target's label its own field rule withholds is not answered; the others are
        McpSyncClient clerk = assistant(CLERK, PASSWORD, "en");
        assertThat(structured(read(clerk, full))).containsEntry("CategoryLabel", "Water")
                                                 .containsEntry("CountryLabel", "Korea, Republic of")
                                                 .containsEntry("Agent", 1)
                                                 .containsEntry("AgentLabel", null);
        assertThat(textOf(read(clerk, full))).doesNotContain("Agent_One");

        // who may read the tickets and nothing they point at gets the ids alone, of either model
        McpSyncClient ticketsOnly = assistant(TICKETS_ONLY, PASSWORD, "en");
        assertThat(structured(read(ticketsOnly, full))).containsEntry("Category", 1)
                                                       .containsEntry("CategoryLabel", null)
                                                       .containsEntry("Country", 1)
                                                       .containsEntry("CountryLabel", null);
        assertThat(rows(ticketsOnly, Map.of())).allSatisfy(row -> assertThat(row).containsEntry("CategoryLabel", null)
                                                                                 .containsEntry("AgentLabel", null)
                                                                                 .containsEntry("CountryLabel", null));

        // more rows are not more statements: the labels of a page are one read per relation
        Map<String, Integer> few = statementsOfSearch();
        assertThat(few.keySet()).anyMatch(sql -> sql.contains("LABELDESK_CATEGORY"));
        for (int i = 0; i < 12; i++) {
            createTicket("More " + i, "\"Category\":" + (1 + i % 2) + ",\"Agent\":1,\"Country\":" + (1 + i % 2));
        }
        assertEquals(total(few), total(statementsOfSearch()), "a search reads its labels once, however many rows it answers");
    }

    private static int total(Map<String, Integer> statements) {
        return statements.values()
                         .stream()
                         .mapToInt(Integer::intValue)
                         .sum();
    }

    private Map<String, Integer> statementsOfSearch() throws Exception {
        DirigibleTestTenant tenant = DirigibleTestTenant.createDefaultTenant();
        Map<String, Integer> statements;
        StatementCounter.begin();
        try {
            mvc.perform(MockMvcRequestBuilders.get(TICKETS + "/tools/find_tickets")
                                              .with(httpBasic(tenant.getUsername(), tenant.getPassword())))
               .andExpect(status().isOk());
        } finally {
            statements = StatementCounter.end();
        }
        return statements;
    }

    private static CallToolResult read(McpSyncClient assistant, int id) {
        CallToolResult result = assistant.tool("ticket")
                                         .arguments(Map.of("id", id))
                                         .call();
        assertThat(result.isError()).as(textOf(result))
                                    .isNotEqualTo(Boolean.TRUE);
        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(McpSyncClient assistant, Map<String, Object> arguments) {
        CallToolResult result = assistant.tool("find_tickets")
                                         .arguments(arguments)
                                         .call();
        assertThat(result.isError()).as(textOf(result))
                                    .isNotEqualTo(Boolean.TRUE);
        return (List<Map<String, Object>>) structured(result).get("items");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> structured(CallToolResult result) {
        return (Map<String, Object>) result.structuredContent();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> properties(Map<String, Object> schema) {
        return (Map<String, Map<String, Object>>) schema.get("properties");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> itemProperties(Map<String, Object> schema) {
        return properties((Map<String, Object>) properties(schema).get("items")
                                                                  .get("items"));
    }

    private static Tool tool(McpSyncClient assistant, String name) {
        return assistant.listTools()
                        .list()
                        .tools()
                        .stream()
                        .filter(tool -> name.equals(tool.name()))
                        .findFirst()
                        .orElseThrow();
    }

    private static String textOf(CallToolResult result) {
        return result.content()
                     .stream()
                     .filter(TextContent.class::isInstance)
                     .map(content -> ((TextContent) content).text())
                     .reduce("", String::concat);
    }

    private McpSyncClient assistant(String user, String password, String language) {
        String basic = "Basic " + Base64.getEncoder()
                                        .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:" + port + "/services/mcp/" + PROJECT)
                                                                 .requestCustomizer(
                                                                         McpHttpRequestCustomizer.fromSync((request, headers, context) -> {
                                                                             headers.set("Authorization", basic);
                                                                             headers.set("Accept-Language", language);
                                                                         }))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    private int createTicket(String title, String relations) {
        String body = "{\"Title\":\"" + title + "\"" + (relations == null ? "" : "," + relations) + "}";
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(TICKETS)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generate(String project, String intent) {
        String path = projectPath(project) + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(intent.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, intent.getBytes(StandardCharsets.UTF_8));
        }
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          // what the model says of labels and of what is kept out is read by the generation
                                                          .body("warnings", not(hasItem(containsString("no generation stage claims it"))))
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
    }

    private void publish(String project) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(PROJECT, OWNER)) {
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
