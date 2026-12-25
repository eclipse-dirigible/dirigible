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
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectUtil;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.util.SynchronizationUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import io.restassured.http.ContentType;

/**
 * The sample {@code sample-intent-assistant} goes from its intent to an answered question, as the
 * help pages on connecting an assistant describe it (#9355): the intent is generated and published,
 * an administrator turns assistant access on for the tenant through the endpoint the Settings
 * screen uses, and the protocol's reference client, signed in as a support agent, lists and calls
 * the tools - the four the intent generates and the one a hand-written class under {@code custom/}
 * answers - at the application's address and at the address of every application. A person without
 * the agent's role is offered none of them, the fields the intent keeps out of tools never leave,
 * and the record of calls names the tools without what they answered.
 */
class IntentAssistantSampleIT extends IntegrationTest {

    private static final String PROJECT = "sample-intent-assistant";
    private static final String WORKSPACE = "workspace";
    private static final String GENERATE =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APPLICATION_ENDPOINT = "/services/mcp/" + PROJECT;
    private static final String EVERY_APPLICATION_ENDPOINT = "/services/mcp";
    private static final String ACCESS = "/services/security/mcp/access";
    private static final String CALLS = "/services/security/mcp/administration/calls";
    private static final String AGENT = "sample-agent";
    private static final String OUTSIDER = "sample-outsider";
    private static final String PASSWORD = "assistant-sample-it-password";
    private static final String TOOLS_KEPT_OUT = "Call before noon";
    private static final String EMAIL_KEPT_OUT = "orders@northwind.example";

    @LocalServerPort
    private int port;

    @Autowired
    private ProjectUtil projectUtil;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private IRepository repository;

    @Test
    void the_sample_answers_an_assistant_once_its_tenant_turns_assistants_on() {
        projectUtil.copyResourceProjectToDefaultUserWorkspace(PROJECT);
        generate();
        publish();
        securityUtil.createUserInDefaultTenant(AGENT, PASSWORD, "SupportAgent");
        securityUtil.createUserInDefaultTenant(OUTSIDER, PASSWORD);

        // off until the tenant turns it on: the endpoint answers as if there were none
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")
                                                 .when()
                                                 .post(APPLICATION_ENDPOINT)
                                                 .then()
                                                 .statusCode(404));
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body("{\"enabled\":true}")
                                                 .when()
                                                 .put(ACCESS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("enabled", equalTo(true)));

        // the agent is offered what the intent declares, described as it describes it
        McpSyncClient agent = assistant(APPLICATION_ENDPOINT, AGENT);
        Map<String, Tool> tools = toolsOf(agent);
        assertThat(tools).containsOnlyKeys("ticket", "find_tickets", "find_customers", "tickets_by_status", "oldest_open_tickets");
        assertThat(tools.get("find_tickets")
                        .description()).isEqualTo("Finds tickets by their status or their customer, or by a word of their subject.");

        // the seeded data answers: the open tickets, by a status argument
        assertThat(column(items(agent.tool("find_tickets")
                                     .arguments(Map.of("Status", 1))
                                     .call()),
                "Subject")).containsExactlyInAnyOrder("Invoice 2041 shows the wrong address", "Export of last month's orders");
        // each names its customer and its status, not only their ids (#9558)
        assertThat(column(items(agent.tool("find_tickets")
                                     .arguments(Map.of("Customer", 2))
                                     .call()),
                "StatusLabel")).containsExactlyInAnyOrder("Open", "Closed");
        // a found ticket is read by the id the search answers
        List<Map<String, Object>> found = items(agent.tool("find_tickets")
                                                     .arguments(Map.of("query", "invoice"))
                                                     .call());
        assertThat(column(found, "Id")).containsExactly(1);
        CallToolResult ticket = agent.tool("ticket")
                                     .arguments(Map.of("id", found.get(0)
                                                                  .get("Id")))
                                     .call();
        assertThat(structured(ticket)).containsEntry("Subject", "Invoice 2041 shows the wrong address")
                                      .containsEntry("Priority", "HIGH")
                                      .containsEntry("Customer", 1)
                                      .containsEntry("CustomerLabel", "Northwind Traders")
                                      .containsEntry("StatusLabel", "Open")
                                      .doesNotContainKey("InternalNote");
        assertThat(textOf(ticket)).doesNotContain(TOOLS_KEPT_OUT);
        CallToolResult customers = agent.tool("find_customers")
                                        .arguments(Map.of("City", "Sofia"))
                                        .call();
        assertThat(column(items(customers), "Name")).containsExactly("Northwind Traders");
        assertThat(textOf(customers)).doesNotContain(EMAIL_KEPT_OUT);
        assertThat(items(agent.tool("tickets_by_status")
                              .call())).hasSize(3);
        // the hand-written tool: still open, the longest waiting first
        assertThat(column(items(agent.tool("oldest_open_tickets")
                                     .call()),
                "id")).containsExactly(1, 2, 3);

        // a plain JSON-RPC message, as the help page tries a tool with curl
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                                                         + "\"params\":{\"name\":\"ticket\",\"arguments\":{\"id\":2}}}")
                                                 .when()
                                                 .post(APPLICATION_ENDPOINT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("result.structuredContent.Subject", equalTo("Add a second delivery address")),
                AGENT, PASSWORD);

        // the address of every application offers the same tools, named after their application
        McpSyncClient everywhere = assistant(EVERY_APPLICATION_ENDPOINT, AGENT);
        assertThat(toolsOf(everywhere)).containsKey(PROJECT + "__ticket");
        assertThat(structured(everywhere.tool(PROJECT + "__ticket")
                                        .arguments(Map.of("id", 3))
                                        .call())).containsEntry("Subject", "Export of last month's orders");

        // a person without the agent's role is shown none of them and answered by none
        McpSyncClient outsider = assistant(APPLICATION_ENDPOINT, OUTSIDER);
        assertThat(toolsOf(outsider)).isEmpty();
        CallToolResult refused = outsider.tool(Tool.builder("ticket", Map.of("type", "object"))
                                                   .build())
                                         .arguments(Map.of("id", 1))
                                         .call();
        assertThat(refused.isError()).isTrue();
        assertThat(textOf(refused)).doesNotContain("Invoice 2041");

        // the record names who called which tool, never what it answered
        restAssuredExecutor.execute(() -> given().queryParam("application", PROJECT)
                                                 .when()
                                                 .get(CALLS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("calls.tool", hasItem("oldest_open_tickets"))
                                                 .body("calls.person", hasItem(AGENT))
                                                 .body("calls.findAll { it.person == '" + AGENT + "' }.outcome", everyItem(equalTo("OK")))
                                                 .body(not(containsString("Invoice 2041"))));
    }

    private void generate() {
        AtomicReference<List<Map<String, Object>>> generations = new AtomicReference<>();
        restAssuredExecutor.execute(() -> generations.set(given().when()
                                                                 .post(GENERATE)
                                                                 .then()
                                                                 .statusCode(200)
                                                                 // the hand-written class says what the intent says
                                                                 .body("warnings", not(hasItem(containsString("oldest_open_tickets"))))
                                                                 .extract()
                                                                 .jsonPath()
                                                                 .getList("codeGenerations")));
        for (Map<String, Object> generation : generations.get()) {
            assertEquals(Boolean.TRUE, generation.get("generated"),
                    "generating code from " + generation.get("path") + " failed: " + generation.get("error"));
        }
    }

    private void publish() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
        SynchronizationUtil.waitForSynchronizationExecution();
        // every class compiled and wired, every tool tells the assistant the shape of its answer
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location.startsWith('/" + PROJECT + "/') }", empty()));
    }

    private McpSyncClient assistant(String endpoint, String user) {
        String basic = "Basic " + Base64.getEncoder()
                                        .encodeToString((user + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:" + port + endpoint)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", basic)))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    private static Map<String, Tool> toolsOf(McpSyncClient assistant) {
        Map<String, Tool> tools = new LinkedHashMap<>();
        assistant.listTools()
                 .list()
                 .tools()
                 .forEach(tool -> tools.put(tool.name(), tool));
        return tools;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> structured(CallToolResult result) {
        assertThat(result.isError()).as(textOf(result))
                                    .isNotEqualTo(Boolean.TRUE);
        return (Map<String, Object>) result.structuredContent();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(CallToolResult result) {
        return (List<Map<String, Object>>) structured(result).get("items");
    }

    private static List<Object> column(List<Map<String, Object>> rows, String property) {
        return rows.stream()
                   .map(row -> row.get(property))
                   .toList();
    }

    private static String textOf(CallToolResult result) {
        return result.content()
                     .stream()
                     .filter(TextContent.class::isInstance)
                     .map(content -> ((TextContent) content).text())
                     .reduce("", String::concat);
    }

    @AfterEach
    void unpublish() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(200));
        String workspaceProject = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
        if (repository.hasCollection(workspaceProject)) {
            repository.removeCollection(workspaceProject);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
