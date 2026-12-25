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
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
 * The tools an intent declares ({@code tools:}) are the tools its application offers at its Model
 * Context Protocol endpoint (#9351).
 *
 * <p>
 * An intent with a read, a search, a report and an endpoint tool is generated and published, and
 * the protocol's reference client reads the list and calls each tool as four users: the
 * administrator, a reader of the entity, a reader of the report and a user with no role. A user
 * without the read permission of what a tool reads is neither shown the tool nor answered by it,
 * and the field declared {@code tools: false} is in no tool's result and in no schema, while the
 * REST API keeps answering it. A field only one role may see ({@code visibleTo}) is withheld inside
 * a tool as well: answered empty, and not looked in by a search. A search that chooses its fields
 * answers the record's id all the same (#9557). The endpoint class is the developer's from its
 * first Generate: a description changed only in the intent leaves the class as it is and is told as
 * a warning naming both descriptions. An endpoint tool names its own roles (#9805): the scaffold
 * carries them, so only a holder of one is offered the tool and answered by it; one that names none
 * is offered to every user and is told as a warning, and roles changed only in the intent leave the
 * class as it is and are told as a warning naming both lists.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentToolsIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "tooldesk";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String CUSTOMERS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/customer/CustomerController";
    private static final String COUNTRIES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/country/CountryController";
    private static final String MCP = "/services/mcp/" + PROJECT;
    private static final String PASSWORD = "intent-tools-it-password";
    private static final String ADMIN = "admin";
    private static final String CUSTOMER_READER = "customer-reader";
    private static final String REPORT_READER = "report-reader";
    private static final String FINANCE = "finance-holder";
    private static final String GENERATE =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String STRANGER = "no-role-holder";
    private static final String RATING = "Triple-Z";
    private static final String TAX_NUMBER = "BG-831-SECRET";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: tooldesk
            description: customers offered to assistants as task-shaped tools

            entities:
              - name: Country
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Customer
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: name,        type: string, required: true, length: 80, description: The name the customer trades under }
                  - { name: city,        type: string, length: 80 }
                  - { name: creditLimit, type: decimal, precision: 18, scale: 2 }
                  - { name: since,       type: date }
                  - { name: taxNumber,   type: string, length: 30, tools: false }
                  - { name: rating,      type: string, length: 20, visibleTo: [Finance] }
                relations:
                  - { name: country, kind: manyToOne, to: Country }

            reports:
              - name: CustomersByCity
                source: Customer
                dimensions: [city]
                measures: ["count(*)", "sum(creditLimit)"]

            permissions:
              - { role: Finance, description: Reads what a customer is rated, can: [Customer:write], additive: true }

            tools:
              - name: customer
                title: Customer card
                description: Reads one customer by its id.
                read: Customer
              - name: find_customers
                title: Find "our" customers
                description: Finds customers by their city, their country or a part of their name.
                search: Customer
                by: [city, country, since]
                text: [name, rating]
                fields: [name, city, country]
              - name: customers_by_city
                title: Customers by city
                description: How many customers each city has, and the credit they are allowed together.
                report: CustomersByCity
              - name: top_customers
                title: Customers to call
                description: The customers worth a call this week.
                endpoint: custom.tools.TopCustomers
                roles: [Finance]
              - name: open_calls
                description: The calls nobody has answered yet.
                endpoint: custom.tools.OpenCalls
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

    @BeforeEach
    void turnAssistantAccessOn() {
        // assistant access is off until a tenant turns it on (#9354)
        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                true, List.of(), "mcp-it");
    }

    @Autowired
    private SecurityUtil securityUtil;

    @Test
    void the_declared_tools_are_offered_to_the_users_who_may_read_what_they_read() throws Exception {
        generateProject();
        // the endpoint the intent names is scaffolded once, carrying the tool's name and description
        String scaffold = new String(repository.getResource(PROJECT_PATH + "/custom/tools/TopCustomers.java")
                                               .getContent(),
                StandardCharsets.UTF_8);
        assertThat(scaffold).contains(
                "@Tool(name = \"top_customers\", title = \"Customers to call\", value = \"The customers worth a call this week.\")")
                            // and the roles the intent gives it
                            .contains("@Roles({\"Finance\"})");
        assertThat(generated("custom/tools/OpenCalls.java")).doesNotContain("@Roles(");
        // the tools of an entity and of a report are operations of their own generated controllers
        assertThat(generated("gen/" + PROJECT + "/api/customer/CustomerController.java")).contains("@Tool(name = \"find_customers\"")
                                                                                         .contains("@Get(\"/tools/customer/{id}\")");
        assertThat(generated("gen/customersbycity/api/reports/CustomersByCityController.java")).contains(
                "@Tool(name = \"customers_by_city\"");
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        // every generated tool tells the assistant the shape of its answer, so publish reports none
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location.startsWith('/" + PROJECT + "/') }", empty()));

        securityUtil.createUserInDefaultTenant(CUSTOMER_READER, PASSWORD, PROJECT + ".Customer.CustomerReadOnly");
        securityUtil.createUserInDefaultTenant(REPORT_READER, PASSWORD, PROJECT + ".Report.CustomersByCityReadOnly");
        securityUtil.createUserInDefaultTenant(FINANCE, PASSWORD, "Finance");
        securityUtil.createUserInDefaultTenant(STRANGER, PASSWORD);

        int bulgaria = create(COUNTRIES, "{\"Name\":\"Bulgaria\"}");
        // written by the one role that may write the rating, so it is stored
        int ada = create(CUSTOMERS, FINANCE, PASSWORD,
                "{\"Name\":\"Ада & Co\",\"City\":\"Sofia\",\"CreditLimit\":1200.50,\"Since\":\"2024-03-01\",\"TaxNumber\":\"" + TAX_NUMBER
                        + "\",\"Rating\":\"" + RATING + "\",\"Country\":" + bulgaria + "}");
        create(CUSTOMERS, "{\"Name\":\"Borealis\",\"City\":\"Sofia\",\"CreditLimit\":300,\"Since\":\"2025-01-15\"}");
        create(CUSTOMERS, "{\"Name\":\"Adamant\",\"City\":\"Varna\",\"CreditLimit\":50,\"Country\":" + bulgaria + "}");

        // --- the administrator is offered all four, each as the intent describes it
        McpSyncClient admin = assistant(ADMIN, ADMIN);
        Map<String, Tool> tools = toolsOf(admin);
        assertThat(tools).containsOnlyKeys("customer", "find_customers", "customers_by_city", "top_customers", "open_calls");
        // each with a title for the person: the intent's, or the tool's name as words
        tools.values()
             .forEach(tool -> assertThat(tool.title())
                                                      .isEqualTo(Map.of("customer", "Customer card", "find_customers",
                                                              "Find \"our\" customers", "customers_by_city", "Customers by city",
                                                              "top_customers", "Customers to call", "open_calls", "Open calls")
                                                                    .get(tool.name()))
                                                      .isEqualTo(tool.annotations()
                                                                     .title()));
        assertThat(tools.get("find_customers")
                        .description()).isEqualTo("Finds customers by their city, their country or a part of their name.");

        // the read: every field the entity offers, typed and described - and not the one kept out of tools
        Tool read = tools.get("customer");
        assertThat(properties(read.outputSchema())).containsOnlyKeys("Id", "Name", "City", "CreditLimit", "Since", "Rating", "Country",
                "CountryLabel");
        assertThat(properties(read.outputSchema()).get("Name")).containsEntry("description", "The name the customer trades under");
        assertThat(properties(read.inputSchema())).containsOnlyKeys("id");
        CallToolResult customer = admin.tool("customer")
                                       .arguments(Map.of("id", ada))
                                       .call();
        assertThat(customer.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(structured(customer)).containsEntry("Name", "Ада & Co")
                                        .containsEntry("City", "Sofia")
                                        .containsEntry("Since", "2024-03-01")
                                        .containsEntry("Country", bulgaria)
                                        .containsEntry("CountryLabel", "Bulgaria")
                                        .doesNotContainKey("TaxNumber");
        assertThat(textOf(customer)).doesNotContain(TAX_NUMBER)
                                    .doesNotContain("TaxNumber");
        ValidationResponse conforms = new DefaultJsonSchemaValidator().validate(read.outputSchema(), customer.structuredContent());
        assertThat(conforms.valid()).as(conforms.errorMessage())
                                    .isTrue();
        // the REST API of the entity is what it was: the field is still answered there
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(CUSTOMERS + "/" + ada)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("TaxNumber", equalTo(TAX_NUMBER)));

        // the search: its arguments are the declared ones, its rows the chosen fields
        Tool search = tools.get("find_customers");
        assertThat(properties(search.inputSchema())).containsOnlyKeys("City", "Country", "Since", "query", "limit", "offset");
        assertThat(properties(search.inputSchema()).get("Country")).containsEntry("type", "integer");
        // and the id, which fields: does not name, so a found record can be read or changed by another tool
        assertThat(itemProperties(search.outputSchema())).containsOnlyKeys("Id", "Name", "City", "Country", "CountryLabel");
        assertThat(itemProperties(search.outputSchema()).get("Id")).containsEntry("type", List.of("integer", "null"))
                                                                   .containsKey("description");
        CallToolResult found = admin.tool("find_customers")
                                    .arguments(Map.of("query", "ада"))
                                    .call();
        assertThat(items(found)).singleElement()
                                .satisfies(row -> assertThat(row).containsEntry("Id", ada));
        ValidationResponse foundConforms = new DefaultJsonSchemaValidator().validate(search.outputSchema(), found.structuredContent());
        assertThat(foundConforms.valid()).as(foundConforms.errorMessage())
                                         .isTrue();
        assertThat(names(admin, Map.of("City", "Sofia"))).containsExactly("Ада & Co", "Borealis");
        assertThat(names(admin, Map.of("Country", bulgaria))).containsExactly("Ада & Co", "Adamant");
        // text is looked for whatever its case, a date is read as the field's type
        assertThat(names(admin, Map.of("query", "ADA"))).containsExactly("Adamant");
        assertThat(names(admin, Map.of("query", "ада"))).containsExactly("Ада & Co");
        assertThat(names(admin, Map.of("Since", "2025-01-15"))).containsExactly("Borealis");
        assertThat(names(admin, Map.of("City", "Sofia", "query", "bor"))).containsExactly("Borealis");
        assertThat(names(admin, Map.of("limit", 1, "offset", 1))).containsExactly("Borealis");
        assertThat(textOf(admin.tool("find_customers")
                               .call())).doesNotContain(TAX_NUMBER);

        // the report: its rows, typed
        Tool report = tools.get("customers_by_city");
        assertThat(itemProperties(report.outputSchema())).isNotEmpty();
        CallToolResult byCity = admin.tool("customers_by_city")
                                     .call();
        assertThat(byCity.isError()).isNotEqualTo(Boolean.TRUE);
        List<Map<String, Object>> cities = items(byCity);
        assertThat(cities).hasSize(2);
        assertThat(cities).anySatisfy(row -> assertThat(row.values()).contains("Sofia", 2));
        assertThat(cities).anySatisfy(row -> assertThat(row.values()).contains("Varna", 1));
        ValidationResponse reportConforms = new DefaultJsonSchemaValidator().validate(report.outputSchema(), byCity.structuredContent());
        assertThat(reportConforms.valid()).as(reportConforms.errorMessage())
                                          .isTrue();

        // the endpoint: the scaffold compiles as written and answers its empty, typed result
        assertThat(items(admin.tool("top_customers")
                              .call())).isEmpty();

        // --- a reader of the entity is offered its tools, not the report's
        McpSyncClient reader = assistant(CUSTOMER_READER, PASSWORD);
        assertThat(toolsOf(reader)).containsOnlyKeys("customer", "find_customers", "open_calls");
        // the endpoint tool names the Finance role, which the reader does not hold: not offered, not
        // answered
        assertThat(reader.tool(unlisted("top_customers"))
                         .call()
                         .isError()).isTrue();
        assertThat(names(reader, Map.of("City", "Varna"))).containsExactly("Adamant");
        assertThat(reader.tool(unlisted("customers_by_city"))
                         .call()
                         .isError()).isTrue();

        // a field the reader's role may not see is withheld inside a tool too: answered empty, never looked
        // in
        assertThat(structured(reader.tool("customer")
                                    .arguments(Map.of("id", ada))
                                    .call())).containsEntry("Name", "Ада & Co")
                                             .containsEntry("Rating", null)
                                             // nor may they read the countries, so the id has no name (#9558)
                                             .containsEntry("Country", bulgaria)
                                             .containsEntry("CountryLabel", null);
        assertThat(names(reader, Map.of("query", RATING))).isEmpty();
        McpSyncClient finance = assistant(FINANCE, PASSWORD);
        assertThat(structured(finance.tool("customer")
                                     .arguments(Map.of("id", ada))
                                     .call())).containsEntry("Rating", RATING);
        assertThat(names(finance, Map.of("query", RATING.toLowerCase()))).containsExactly("Ада & Co");
        // the holder of the role the endpoint tool names is offered it and answered by it
        assertThat(toolsOf(finance)).containsKeys("top_customers", "open_calls");
        assertThat(items(finance.tool("top_customers")
                                .call())).isEmpty();

        // --- a reader of the report is offered the report's tool, not the entity's
        McpSyncClient reportReader = assistant(REPORT_READER, PASSWORD);
        assertThat(toolsOf(reportReader)).containsOnlyKeys("customers_by_city", "open_calls");
        assertThat(items(reportReader.tool("customers_by_city")
                                     .call())).hasSize(2);
        assertThat(reportReader.tool(unlisted("customer"))
                               .arguments(Map.of("id", ada))
                               .call()
                               .isError()).isTrue();

        // --- a user with no role is shown neither and answered by neither
        McpSyncClient stranger = assistant(STRANGER, PASSWORD);
        // ... but for the endpoint tool that names no roles, which every user is offered and answered by
        assertThat(toolsOf(stranger)).containsOnlyKeys("open_calls");
        assertThat(items(stranger.tool("open_calls")
                                 .call())).isEmpty();
        assertThat(stranger.tool(unlisted("top_customers"))
                           .call()
                           .isError()).isTrue();
        CallToolResult refusedRead = stranger.tool(unlisted("customer"))
                                             .arguments(Map.of("id", ada))
                                             .call();
        assertThat(refusedRead.isError()).isTrue();
        assertThat(textOf(refusedRead)).doesNotContain("Ада");
        CallToolResult refusedSearch = stranger.tool(unlisted("find_customers"))
                                               .call();
        assertThat(refusedSearch.isError()).isTrue();
        assertThat(textOf(refusedSearch)).doesNotContain("Ада");
        assertThat(stranger.tool(unlisted("customers_by_city"))
                           .call()
                           .isError()).isTrue();

        // --- the endpoint class is the developer's: a description changed only in the intent is told, the
        // class is kept
        writeProjectFile("app.intent",
                INTENT_YAML.replace("The customers worth a call this week.", "The customers nobody has called this month."));
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("warnings",
                                                         hasItem(allOf(containsString("tool [top_customers]"),
                                                                 containsString("[custom.tools.TopCustomers]"),
                                                                 containsString("[The customers nobody has called this month.]"),
                                                                 containsString("[The customers worth a call this week.]")))));
        assertThat(generated("custom/tools/TopCustomers.java")).isEqualTo(scaffold);

        // --- and so are its roles: a tool whose roles are dropped from the intent keeps the class's,
        // untold;
        // one given other roles than its class carries is told, with both lists
        writeProjectFile("app.intent", INTENT_YAML.replace("    roles: [Finance]\n", "")
                                                  .replace("    endpoint: custom.tools.OpenCalls\n",
                                                          "    endpoint: custom.tools.OpenCalls\n    roles: [Finance]\n"));
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(GENERATE)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("warnings", not(hasItem(containsString("tool [top_customers]"))))
                                                 .body("warnings",
                                                         hasItem(allOf(containsString("tool [open_calls] declares the roles [Finance]"),
                                                                 containsString("[custom.tools.OpenCalls] carries no @Roles")))));
        assertThat(generated("custom/tools/TopCustomers.java")).isEqualTo(scaffold);
        assertThat(generated("custom/tools/OpenCalls.java")).doesNotContain("@Roles(");
    }

    private List<String> names(McpSyncClient assistant, Map<String, Object> arguments) {
        CallToolResult found = assistant.tool("find_customers")
                                        .arguments(arguments)
                                        .call();
        assertThat(found.isError()).as(textOf(found))
                                   .isNotEqualTo(Boolean.TRUE);
        return items(found).stream()
                           .map(row -> String.valueOf(row.get("Name")))
                           .toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(CallToolResult result) {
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
        assertThat(schema).as("the schema")
                          .isNotNull();
        return (Map<String, Map<String, Object>>) schema.get("properties");
    }

    /** The properties of one row of a tool that answers {@code { items: [...] }}. */
    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> itemProperties(Map<String, Object> schema) {
        Map<String, Object> items = (Map<String, Object>) properties(schema).get("items")
                                                                            .get("items");
        return properties(items);
    }

    private static Map<String, Tool> toolsOf(McpSyncClient assistant) {
        Map<String, Tool> tools = new LinkedHashMap<>();
        assistant.listTools()
                 .list()
                 .tools()
                 .forEach(tool -> tools.put(tool.name(), tool));
        return tools;
    }

    /**
     * A tool the server did not list for this user: the client calls by name only what is listed, so
     * the call is made with a definition it did not get from the server, as a client that kept an
     * earlier list would.
     */
    private static Tool unlisted(String name) {
        return Tool.builder(name, Map.of("type", "object"))
                   .build();
    }

    private static String textOf(CallToolResult result) {
        return result.content()
                     .stream()
                     .filter(TextContent.class::isInstance)
                     .map(content -> ((TextContent) content).text())
                     .reduce("", String::concat);
    }

    private McpSyncClient assistant(String user, String password) {
        String basic = "Basic " + Base64.getEncoder()
                                        .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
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

    private int create(String controller, String body) {
        return create(controller, ADMIN, ADMIN, body);
    }

    private int create(String controller, String user, String password, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                user, password, TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeProjectFile("app.intent", INTENT_YAML);
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post(GENERATE)
                                                          .then()
                                                          .statusCode(200)
                                                          // the tools the model carries are read by the controller templates
                                                          .body("warnings", not(hasItem(containsString("no generation stage claims it"))))
                                                          // and the endpoint class it has just scaffolded is what the intent says
                                                          .body("warnings", not(hasItem(containsString("tool [top_customers]"))))
                                                          // and the one no role restricts is told
                                                          .body("warnings",
                                                                  hasItem(allOf(containsString("tool [open_calls] declares no roles"),
                                                                          containsString("[custom.tools.OpenCalls] carries no @Roles"))))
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
