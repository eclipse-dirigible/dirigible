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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;

import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator.ValidationResponse;
import io.modelcontextprotocol.json.schema.jackson3.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The schema of a client Java operation is the same in the OpenAPI document and in the tool list of
 * the application's Model Context Protocol endpoint (#9349).
 *
 * <p>
 * An intent application is generated and published, and a hand-written controller beside it offers
 * the generated entity to assistants. The response schema the OpenAPI document shows for the tool's
 * operation is the one it shows for the generated controller's read of the same entity, and the
 * tool's {@code outputSchema} - read with the protocol's reference client - is that schema in JSON
 * Schema 2020-12, the one difference being how a property that may be {@code null} is written. A
 * call answers {@code structuredContent} that conforms to the schema, and an opted-in operation
 * whose answer has no schema is reported in the Problems view at publish.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class McpTypedSchemasIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "mcpschemas";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATED = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/invoice/InvoiceController";
    private static final String TOOLS = "/services/java/" + PROJECT + "/custom/InvoiceTools";
    private static final String MCP = "/services/mcp/" + PROJECT;
    private static final String GROUP = "/services/mcp";
    private static final String TOOLS_LOCATION = "/" + PROJECT + "/custom/InvoiceTools.java";
    private static final String BASIC_ADMIN = "Basic " + Base64.getEncoder()
                                                               .encodeToString("admin:admin".getBytes(StandardCharsets.UTF_8));
    private static final long TIMEOUT_SECONDS = 90;
    private static final JsonMapper JSON = JsonMapper.builder()
                                                     .build();

    private static final String INTENT_YAML = """
            name: mcpschemas
            description: invoices offered to assistants as typed tools

            entities:
              - name: Invoice
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: customer, type: string, required: true, length: 80, description: The customer the invoice is addressed to }
                  - { name: total,    type: decimal, precision: 18, scale: 2 }
                  - { name: note,     type: string, length: 200, label: Internal note }
            """;

    private static final String TOOLS_JAVA = """
            package custom;

            import java.util.List;
            import java.util.Map;

            import gen.mcpschemas.data.invoice.InvoiceEntity;
            import gen.mcpschemas.data.invoice.InvoiceRepository;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.mcp.Tool;
            import org.eclipse.dirigible.sdk.platform.Documentation;

            @Controller
            public class InvoiceTools {

                private final InvoiceRepository repository;

                public InvoiceTools(InvoiceRepository repository) {
                    this.repository = repository;
                }

                @Get("/{id}")
                @Tool(value = "Reads one invoice by its id.", name = "invoice_by_id")
                public InvoiceEntity byId(@PathParam("id") @Documentation("The id of the invoice") Integer id) {
                    return repository.findById(id);
                }

                @Get("/list")
                @Tool(value = "Lists every invoice.", name = "invoices")
                public List<InvoiceEntity> all() {
                    return repository.findAll();
                }

                @Get("/totals")
                @Tool(value = "Counts the invoices.", name = "invoice_totals")
                public Map<String, Object> totals() {
                    return Map.of("count", repository.count());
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
    private McpTenantAccessService assistantAccess;

    @BeforeEach
    void turnAssistantAccessOn() {
        // assistant access is off until a tenant turns it on (#9354)
        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                true, List.of(), "mcp-it");
    }

    @Test
    void the_openapi_document_and_the_tool_list_describe_an_operation_with_one_schema() throws Exception {
        generateProject();
        writeProjectFile("custom/InvoiceTools.java", TOOLS_JAVA);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int invoice = create("{\"Customer\":\"Ада & Co\",\"Total\":120.50}");

        JsonNode openApi = openApi();
        JsonNode toolAnswer = responseSchema(openApi, TOOLS + "/{id}");
        // the tool's operation and the generated controller's read answer the same entity, described alike
        assertThat(toolAnswer).isEqualTo(responseSchema(openApi, GENERATED + "/{id}"));
        // the generated entity: its columns typed, the required ones listed, the authored words beside them
        assertThat(toolAnswer.path("required")
                             .valueStream()
                             .map(JsonNode::asString)
                             .toList()).contains("Id", "Customer");
        JsonNode properties = toolAnswer.path("properties");
        assertThat(properties.path("Id")
                             .path("type")
                             .asString()).isEqualTo("integer");
        assertThat(properties.path("Customer")
                             .path("type")
                             .asString()).isEqualTo("string");
        assertThat(properties.path("Customer")
                             .path("maxLength")
                             .asInt()).isEqualTo(80);
        assertThat(properties.path("Customer")
                             .path("description")
                             .asString()).isEqualTo("The customer the invoice is addressed to");
        assertThat(properties.path("Total")
                             .path("type")
                             .asString()).isEqualTo("number");
        assertThat(properties.path("Note")
                             .path("description")
                             .asString()).isEqualTo("Internal note");

        McpSyncClient assistant = assistant(MCP);
        Map<String, Tool> tools = new LinkedHashMap<>();
        assistant.listTools()
                 .list()
                 .tools()
                 .forEach(tool -> tools.put(tool.name(), tool));
        assertThat(tools).containsOnlyKeys("invoice_by_id", "invoices", "invoice_totals");

        Tool byId = tools.get("invoice_by_id");
        assertThat(tree(openApi30(byId.outputSchema()))).isEqualTo(requiredSorted(toolAnswer));
        assertThat(tree(openApi30(tools.get("invoices")
                                       .outputSchema()))).isEqualTo(requiredSorted(responseSchema(openApi, TOOLS + "/list")));
        // a Map says nothing about the fields of its answer, so the tool declares none
        assertThat(tools.get("invoice_totals")
                        .outputSchema()).isNull();
        // the parameter: the same schema and the same words in both documents
        JsonNode parameter = parameter(openApi, TOOLS + "/{id}", "id");
        Map<String, Object> idInput = property(byId.inputSchema(), "id");
        assertThat(idInput).containsEntry("description", "The id of the invoice");
        assertThat(tree(idInput)).isEqualTo(parameter.path("schema"));
        assertThat(parameter.path("description")
                            .asString()).isEqualTo("The id of the invoice");

        CallToolResult call = assistant.tool("invoice_by_id")
                                       .arguments(Map.of("id", invoice))
                                       .call();
        assertThat(call.isError()).isNotEqualTo(Boolean.TRUE);
        String text = ((TextContent) call.content()
                                         .get(0)).text();
        AtomicReference<String> viaRest = new AtomicReference<>();
        restAssuredExecutor.execute(() -> viaRest.set(given().when()
                                                             .get(TOOLS + "/" + invoice)
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .asString()));
        assertThat(text).isEqualTo(viaRest.get());
        assertThat(tree(call.structuredContent())).isEqualTo(JSON.readTree(text));
        ValidationResponse conforms = new DefaultJsonSchemaValidator().validate(byId.outputSchema(), call.structuredContent());
        assertThat(conforms.valid()).as(conforms.errorMessage())
                                    .isTrue();

        CallToolResult totals = assistant.tool("invoice_totals")
                                         .call();
        assertThat(totals.structuredContent()).isNull();

        // the endpoint of every application offers the same tool under its project's name, described
        // alike and answering the same structured content
        McpSyncClient group = assistant(GROUP);
        Map<String, Tool> groupTools = new LinkedHashMap<>();
        group.listTools()
             .list()
             .tools()
             .forEach(tool -> groupTools.put(tool.name(), tool));
        Tool groupById = groupTools.get(PROJECT + "__invoice_by_id");
        assertThat(groupById).isNotNull();
        assertThat(requiredSorted(tree(groupById.inputSchema()))).isEqualTo(requiredSorted(tree(byId.inputSchema())));
        assertThat(requiredSorted(tree(groupById.outputSchema()))).isEqualTo(requiredSorted(tree(byId.outputSchema())));
        assertThat(groupTools.get(PROJECT + "__invoice_totals")
                             .outputSchema()).isNull();
        CallToolResult groupCall = group.tool(PROJECT + "__invoice_by_id")
                                        .arguments(Map.of("id", invoice))
                                        .call();
        assertThat(groupCall.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(tree(groupCall.structuredContent())).isEqualTo(JSON.readTree(text));

        // a client of the revision before the stateless one is given an object-rooted schema only
        try (io.modelcontextprotocol.client.McpSyncClient earlier = earlierAssistant()) {
            earlier.initialize();
            Map<String, io.modelcontextprotocol.spec.McpSchema.Tool> earlierTools = new LinkedHashMap<>();
            earlier.listTools()
                   .tools()
                   .forEach(tool -> earlierTools.put(tool.name(), tool));
            assertThat(earlierTools.get("invoice_by_id")
                                   .outputSchema()).containsEntry("type", "object");
            assertThat(earlierTools.get("invoices")
                                   .outputSchema()).isNull();
        }

        // the untyped tool is in front of the developer who wrote it, not only in the log
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location == '" + TOOLS_LOCATION + "' }.cause[0]",
                                                         containsString("has no output schema")),
                TIMEOUT_SECONDS);
    }

    /**
     * The tool list's schema written as the OpenAPI 3.0 document writes it: a type that admits
     * {@code null} is the type with {@code nullable: true}.
     */
    @SuppressWarnings("unchecked")
    private static Object openApi30(Object schema) {
        if (schema instanceof List<?> list) {
            return list.stream()
                       .map(McpTypedSchemasIT::openApi30)
                       .toList();
        }
        if (!(schema instanceof Map<?, ?> map)) {
            return schema;
        }
        Map<String, Object> translated = new LinkedHashMap<>();
        ((Map<String, Object>) map).forEach((key, value) -> {
            if ("type".equals(key) && value instanceof List<?> types) {
                List<Object> rest = new ArrayList<>(types);
                if (rest.remove("null")) {
                    translated.put("nullable", true);
                }
                translated.put("type", rest.size() == 1 ? rest.get(0) : rest);
            } else if ("enum".equals(key) && value instanceof List<?> values) {
                translated.put(key, values.stream()
                                          .filter(java.util.Objects::nonNull)
                                          .toList());
            } else if ("properties".equals(key) && value instanceof Map<?, ?> properties) {
                Map<String, Object> each = new LinkedHashMap<>();
                ((Map<String, Object>) properties).forEach((name, property) -> each.put(name, openApi30(property)));
                translated.put(key, each);
            } else if ("required".equals(key) && value instanceof List<?> names) {
                translated.put(key, names.stream()
                                         .map(String::valueOf)
                                         .sorted()
                                         .toList());
            } else {
                translated.put(key, openApi30(value));
            }
        });
        return translated;
    }

    /**
     * The schema with every {@code required} list in alphabetical order: it is a set, and the reference
     * client does not keep the order the server wrote it in.
     */
    private static JsonNode requiredSorted(JsonNode schema) {
        if (schema.isArray()) {
            ArrayNode sorted = JSON.createArrayNode();
            schema.forEach(item -> sorted.add(requiredSorted(item)));
            return sorted;
        }
        if (!schema.isObject()) {
            return schema;
        }
        ObjectNode sorted = JSON.createObjectNode();
        schema.properties()
              .forEach(entry -> {
                  if ("required".equals(entry.getKey()) && entry.getValue()
                                                                .isArray()) {
                      ArrayNode names = JSON.createArrayNode();
                      entry.getValue()
                           .valueStream()
                           .map(JsonNode::asString)
                           .sorted()
                           .forEach(names::add);
                      sorted.set(entry.getKey(), names);
                  } else {
                      sorted.set(entry.getKey(), requiredSorted(entry.getValue()));
                  }
              });
        return sorted;
    }

    private static JsonNode tree(Object value) {
        return JSON.valueToTree(value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> property(Map<String, Object> schema, String name) {
        return (Map<String, Object>) ((Map<String, Object>) schema.get("properties")).get(name);
    }

    private static JsonNode responseSchema(JsonNode openApi, String path) {
        JsonNode schema = openApi.path("paths")
                                 .path(path)
                                 .path("get")
                                 .path("responses")
                                 .path("200")
                                 .path("content")
                                 .path("application/json")
                                 .path("schema");
        assertThat(schema.isObject()).as("the response schema of GET " + path)
                                     .isTrue();
        return schema;
    }

    private static JsonNode parameter(JsonNode openApi, String path, String name) {
        for (JsonNode parameter : openApi.path("paths")
                                         .path(path)
                                         .path("get")
                                         .path("parameters")) {
            if (name.equals(parameter.path("name")
                                     .asString())) {
                return parameter;
            }
        }
        throw new AssertionError("GET " + path + " declares no parameter " + name);
    }

    private JsonNode openApi() {
        AtomicReference<String> document = new AtomicReference<>();
        restAssuredExecutor.execute(() -> document.set(given().when()
                                                              .get("/services/openapi")
                                                              .then()
                                                              .statusCode(200)
                                                              .body(containsString(TOOLS + "/{id}"))
                                                              .extract()
                                                              .asString()),
                TIMEOUT_SECONDS);
        return JSON.readTree(document.get());
    }

    private McpSyncClient assistant(String endpoint) {
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:" + port + endpoint)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", BASIC_ADMIN)))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    private io.modelcontextprotocol.client.McpSyncClient earlierAssistant() {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                                                                                       .endpoint(MCP)
                                                                                       .addHttpRequestCustomizer((request, method, uri,
                                                                                               body, context) -> request.setHeader(
                                                                                                       "Authorization", BASIC_ADMIN))
                                                                                       .build();
        return io.modelcontextprotocol.client.McpClient.sync(transport)
                                                       .build();
    }

    private int create(String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(GENERATED)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeProjectFile("app.intent", INTENT_YAML);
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
