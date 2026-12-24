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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.DiscoverResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import io.restassured.RestAssured;
import io.restassured.response.Response;

/**
 * An application's Model Context Protocol endpoint, driven by the protocol's reference client
 * rather than by requests written to match the server (#9348).
 *
 * <p>
 * The client signs in with a bearer token of the deployment's identity provider - the
 * {@code keycloak} profile against the mock provider {@link ExternalFrontendIT} runs - so each case
 * acts as a user with that user's roles. A tool call is held to what the same REST call answers for
 * the same user: its body, a refusal by the operation's {@code @Roles} and a refusal by the
 * project's access constraint. One case repeats the round trip with a client of the revision before
 * the stateless one, which is what assistants in use today speak.
 */
@ActiveProfiles("keycloak")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class McpEndpointIT extends IntegrationTest {

    private static final String PROJECT = "mcp-endpoint-it";
    private static final String REST = "/services/java/" + PROJECT + "/demo/Orders";
    private static final String MCP = "/services/mcp/" + PROJECT;

    /** Roles no platform role implies, so a refusal is the role's and not a missing sign-in's. */
    private static final String ACCOUNTANT = "mcp-it-accountant";
    private static final String AUDITOR = "mcp-it-auditor";

    private static final String ORDERS = """
            package demo;

            import java.util.Map;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.QueryParam;
            import org.eclipse.dirigible.sdk.http.Request;
            import org.eclipse.dirigible.sdk.mcp.Tool;
            import org.eclipse.dirigible.sdk.security.Roles;
            import org.eclipse.dirigible.sdk.security.User;

            @Controller
            public class Orders {

                @Get("/open")
                @Tool("Lists the orders of a customer that are not delivered yet.")
                public Map<String, Object> open(@QueryParam("customer") String customer) {
                    // the SDK facades answer from the thread's request: the REST call, also for a tool call
                    return Map.of("customer", String.valueOf(customer), "askedBy", User.getName(), "method", Request.getMethod(),
                            "viaFacade", String.valueOf(Request.getParameter("customer")), "address", Request.getRequestURI());
                }

                @Get("/{id}")
                @Tool(value = "Reads one order by its number.", name = "order_by_id")
                public Map<String, Object> byId(@PathParam("id") long id) {
                    return Map.of("id", id, "total", 120);
                }

                @Get("/count")
                public Map<String, Object> count() {
                    return Map.of("count", 41);
                }

                @Get("/margins")
                @Roles("mcp-it-accountant")
                @Tool("Answers the margin of every open order.")
                public Map<String, Object> margins() {
                    return Map.of("margin", 12);
                }

                @Get("/audit")
                @Tool("Lists who changed an order.")
                public Map<String, Object> audit() {
                    return Map.of("changes", 3);
                }
            }
            """;

    /** The project's own constraint on one operation's address, which names no role in the code. */
    private static final String ACCESS = """
            {
                "constraints": [
                    {
                        "path": "/mcp-endpoint-it/demo/Orders/audit",
                        "method": "GET",
                        "scope": "HTTP",
                        "roles": [ "mcp-it-auditor" ]
                    }
                ]
            }
            """;

    private static ExternalFrontendIT.MockIdentityProvider identityProvider;

    @LocalServerPort
    private int port;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private McpTenantAccessService assistantAccess;

    @BeforeAll
    static void startIdentityProvider() throws Exception {
        identityProvider = ExternalFrontendIT.MockIdentityProvider.start();
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    @AfterAll
    static void stopIdentityProvider() {
        identityProvider.stop();
    }

    @DynamicPropertySource
    static void keycloakProfile(DynamicPropertyRegistry registry) {
        registry.add("DIRIGIBLE_KEYCLOAK_AUTH_SERVER_URL", () -> identityProvider.issuer());
        registry.add("DIRIGIBLE_KEYCLOAK_CLIENT_ID", () -> ExternalFrontendIT.CLIENT_ID);
        registry.add("DIRIGIBLE_KEYCLOAK_CLIENT_SECRET", () -> ExternalFrontendIT.CLIENT_SECRET);
        registry.add("DIRIGIBLE_HOST", () -> "{baseUrl}");
    }

    @BeforeEach
    void publishTheApplication() {
        // assistant access is off until a tenant turns it on (#9354)
        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                true, List.of(), "mcp-it");
        write("/demo/Orders.java", ORDERS, "text/x-java");
        write("/security/orders.access", ACCESS, "application/json");
        synchronizationProcessor.forceProcessSynchronizers();
        // both artefacts are live: the controller answers, and the constraint refuses who it should
        await().atMost(Duration.ofSeconds(90))
               .pollInterval(Duration.ofSeconds(1))
               .untilAsserted(() -> {
                   rest(accountant(), "/count").then()
                                               .statusCode(200);
                   rest(accountant(), "/audit").then()
                                               .statusCode(403);
               });
    }

    @Test
    void anAssistantDiscoversTheApplicationAndListsTheToolsOfItsUser() {
        McpSyncClient assistant = assistantOf(accountant());

        DiscoverResult discovered = assistant.discover();
        assertThat(discovered.supportedVersions()).contains("2026-07-28");
        assertThat(discovered.capabilities()
                             .tools()).isNotNull();

        List<Tool> tools = assistant.listTools()
                                    .list()
                                    .tools();
        // "count" was not opted in, "audit" is behind a constraint this user does not meet
        assertThat(tools).extracting(Tool::name)
                         .containsExactly("Orders_margins", "Orders_open", "order_by_id");
        Tool byId = tools.get(2);
        assertThat(byId.description()).isEqualTo("Reads one order by its number.");
        assertThat(byId.inputSchema()).containsEntry("required", List.of("id"));

        assertThat(assistantOf(clerk()).listTools()
                                       .list()
                                       .tools()).extracting(Tool::name)
                                                .containsExactly("Orders_open", "order_by_id");
        assertThat(assistantOf(auditor()).listTools()
                                         .list()
                                         .tools()).extracting(Tool::name)
                                                  .containsExactly("Orders_audit", "Orders_open", "order_by_id");
    }

    @Test
    void aToolCallAnswersWhatTheRestCallAnswersForThatUser() {
        McpSyncClient assistant = assistantOf(accountant());

        CallToolResult byId = assistant.tool("order_by_id")
                                       .arguments(Map.of("id", 7))
                                       .call();
        assertThat(byId.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(textOf(byId)).isEqualTo(rest(accountant(), "/7").then()
                                                                   .statusCode(200)
                                                                   .extract()
                                                                   .asString());

        CallToolResult open = assistant.tool("Orders_open")
                                       .arguments(Map.of("customer", "Ада & Co"))
                                       .call();
        String viaRest = given().port(port)
                                .auth()
                                .oauth2(accountant())
                                .queryParam("customer", "Ада & Co")
                                .get(REST + "/open")
                                .then()
                                .statusCode(200)
                                .extract()
                                .asString();
        assertThat(textOf(open)).isEqualTo(viaRest)
                                .contains("Ада & Co")
                                .contains("ada")
                                .contains("\"method\":\"GET\"")
                                .contains("\"viaFacade\":\"Ада & Co\"")
                                .contains("\"address\":\"" + REST + "/open\"");

        CallToolResult margins = assistant.tool("Orders_margins")
                                          .call();
        assertThat(textOf(margins)).isEqualTo(rest(accountant(), "/margins").then()
                                                                            .statusCode(200)
                                                                            .extract()
                                                                            .asString());
    }

    @Test
    void aToolCallIsRefusedWhereTheRestCallIs() {
        McpSyncClient assistant = assistantOf(clerk());

        // The list leaves both tools out for this user, and the client calls by name only what is
        // listed - so the calls are made with a definition the client did not get from the server,
        // as a client that kept an earlier list would.
        // by the operation's @Roles: the same refusal, word for word
        CallToolResult margins = assistant.tool(unlisted("Orders_margins"))
                                          .call();
        assertThat(margins.isError()).isTrue();
        String refusedViaRest = rest(clerk(), "/margins").then()
                                                         .statusCode(403)
                                                         .extract()
                                                         .asString();
        assertThat(refusedViaRest).contains("mcp-it-accountant");
        assertThat(withoutRequestId(textOf(margins))).isEqualTo(withoutRequestId(refusedViaRest));

        // by the project's access constraint, which the REST call meets in the security filter
        rest(clerk(), "/audit").then()
                               .statusCode(403);
        CallToolResult audit = assistant.tool(unlisted("Orders_audit"))
                                        .call();
        assertThat(audit.isError()).isTrue();
        assertThat(textOf(audit)).startsWith("Forbidden")
                                 .doesNotContain("changes");

        CallToolResult auditOfTheAuditor = assistantOf(auditor()).tool("Orders_audit")
                                                                 .call();
        assertThat(auditOfTheAuditor.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(textOf(auditOfTheAuditor)).isEqualTo(rest(auditor(), "/audit").then()
                                                                                 .statusCode(200)
                                                                                 .extract()
                                                                                 .asString());
    }

    @Test
    void anOperationThatWasNotOptedInIsNotCallable() {
        McpSyncClient assistant = assistantOf(accountant());

        // the operation exists and answers over REST
        rest(accountant(), "/count").then()
                                    .statusCode(200);
        // the client does not find it in the list, and the server knows no such tool
        assertThatThrownBy(() -> assistant.tool("Orders_count")
                                          .call()).hasMessageContaining("isn't listed by the server");
        assertThatThrownBy(() -> assistant.tool(unlisted("Orders_count"))
                                          .call()).isInstanceOf(McpException.class)
                                                  .hasMessageContaining("Unknown tool: Orders_count");
        // nor through a tool whose path it shares
        CallToolResult byId = assistant.tool("order_by_id")
                                       .arguments(Map.of("id", "count"))
                                       .call();
        assertThat(byId.isError()).isTrue();
        assertThat(textOf(byId)).doesNotContain("41");
    }

    @Test
    void theEndpointNeedsASignInAndExistsOnlyForAnApplicationWithTools() {
        given().port(port)
               .contentType("application/json")
               .body("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")
               .post(MCP)
               .then()
               .statusCode(401);
        given().port(port)
               .auth()
               .oauth2(accountant())
               .contentType("application/json")
               .body("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")
               .post("/services/mcp/no-such-application")
               .then()
               .statusCode(404);
    }

    @Test
    void aClientOfTheEarlierRevisionIsServedToo() {
        String token = clerk();
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                                                                                       .endpoint(MCP)
                                                                                       .addHttpRequestCustomizer((request, method, uri,
                                                                                               body, context) -> request.setHeader(
                                                                                                       "Authorization", "Bearer " + token))
                                                                                       .build();
        try (io.modelcontextprotocol.client.McpSyncClient assistant = io.modelcontextprotocol.client.McpClient.sync(transport)
                                                                                                              .build()) {
            assistant.initialize();

            assertThat(assistant.listTools()
                                .tools()).extracting(io.modelcontextprotocol.spec.McpSchema.Tool::name)
                                         .containsExactly("Orders_open", "order_by_id");

            io.modelcontextprotocol.spec.McpSchema.CallToolResult byId =
                    assistant.callTool(io.modelcontextprotocol.spec.McpSchema.CallToolRequest.builder("order_by_id")
                                                                                             .arguments(Map.of("id", 7))
                                                                                             .build());
            assertThat(byId.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(((io.modelcontextprotocol.spec.McpSchema.TextContent) byId.content()
                                                                                 .get(0)).text()).isEqualTo(rest(token, "/7").then()
                                                                                                                             .statusCode(
                                                                                                                                     200)
                                                                                                                             .extract()
                                                                                                                             .asString());
        }
    }

    private McpSyncClient assistantOf(String token) {
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:" + port + MCP)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", "Bearer " + token)))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    private Response rest(String token, String path) {
        return given().port(port)
                      .auth()
                      .oauth2(token)
                      .get(REST + path);
    }

    private static String accountant() {
        return identityProvider.idToken("ada", List.of(ACCOUNTANT));
    }

    private static String auditor() {
        return identityProvider.idToken("grace", List.of(AUDITOR));
    }

    private static String clerk() {
        return identityProvider.idToken("bob", List.of("mcp-it-clerk"));
    }

    /** A refusal body without the id of the request it answered, which differs between two requests. */
    private static String withoutRequestId(String refusal) {
        return refusal.replaceAll("\"requestId\":\"[^\"]*\"", "");
    }

    /** A tool definition the server did not list for the caller. */
    private static Tool unlisted(String name) {
        return Tool.builder(name, Map.of("type", "object"))
                   .build();
    }

    private static String textOf(CallToolResult result) {
        assertThat(result.content()).hasSize(1);
        return ((TextContent) result.content()
                                    .get(0)).text();
    }

    private void write(String path, String content, String contentType) {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + path,
                content.getBytes(StandardCharsets.UTF_8), false, contentType, true);
    }

}
