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
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import io.restassured.RestAssured;
import io.restassured.response.Response;

/**
 * The Model Context Protocol endpoint of the group of every application (#9397), driven by the
 * protocol's reference client: two applications installed side by side, both offering a tool named
 * {@code lookup}, the second only to a role of its own.
 *
 * <p>
 * As in {@link McpEndpointIT}, the client signs in with a bearer token of the mock identity
 * provider under the {@code keycloak} profile, and a tool call is held to what the same REST call
 * answers for the same user.
 */
@ActiveProfiles("keycloak")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class McpGroupEndpointIT extends IntegrationTest {

    private static final String SHOP = "mcp-group-shop";
    private static final String WAREHOUSE = "mcp-group-warehouse";
    private static final String SHOP_REST = "/services/java/" + SHOP + "/shop/Orders";
    private static final String WAREHOUSE_REST = "/services/java/" + WAREHOUSE + "/warehouse/Stock";
    private static final String GROUP = "/services/mcp";

    /** A role no platform role implies, so a refusal is the role's and not a missing sign-in's. */
    private static final String STOREKEEPER = "mcp-it-storekeeper";

    private static final String ORDERS = """
            package shop;

            import java.util.Map;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.mcp.Tool;

            @Controller
            public class Orders {

                @Get("/{id}")
                @Tool(value = "Reads one order by its number.", name = "lookup")
                public Map<String, Object> byId(@PathParam("id") long id) {
                    return Map.of("application", "shop", "order", id);
                }

                @Get("/open")
                @Tool("Lists the orders that are not delivered yet.")
                public Map<String, Object> open() {
                    return Map.of("open", 4);
                }
            }
            """;

    private static final String STOCK = """
            package warehouse;

            import java.util.Map;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.mcp.Tool;
            import org.eclipse.dirigible.sdk.security.Roles;

            @Controller
            public class Stock {

                @Get("/{id}")
                @Roles("mcp-it-storekeeper")
                @Tool(value = "Reads the stock of one article by its number.", name = "lookup")
                public Map<String, Object> byId(@PathParam("id") long id) {
                    return Map.of("application", "warehouse", "article", id);
                }

                @Get("/levels")
                @Roles("mcp-it-storekeeper")
                @Tool("Lists the articles below their reorder level.")
                public Map<String, Object> levels() {
                    return Map.of("below", 2);
                }
            }
            """;

    private static final List<String> EVERY_TOOL =
            List.of(SHOP + "__Orders_open", SHOP + "__lookup", WAREHOUSE + "__Stock_levels", WAREHOUSE + "__lookup");

    private static final List<String> SHOP_TOOLS = List.of(SHOP + "__Orders_open", SHOP + "__lookup");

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
    void installBothApplications() {
        // assistant access is off until a tenant turns it on (#9354)
        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                true, List.of(), "mcp-it");
        write(SHOP, "/shop/Orders.java", ORDERS);
        write(WAREHOUSE, "/warehouse/Stock.java", STOCK);
        synchronizationProcessor.forceProcessSynchronizers();
        await().atMost(Duration.ofSeconds(90))
               .pollInterval(Duration.ofSeconds(1))
               .untilAsserted(() -> {
                   rest(storekeeper(), SHOP_REST + "/open").then()
                                                           .statusCode(200);
                   rest(storekeeper(), WAREHOUSE_REST + "/levels").then()
                                                                  .statusCode(200);
               });
    }

    @Test
    void oneConnectionListsTheToolsOfEveryApplicationTheCallerMayUse() {
        assertThat(names(assistantOf(storekeeper()))).containsExactlyElementsOf(EVERY_TOOL);

        // the descriptions are the applications' own; the group adds no tool and changes none
        Tool warehouseLookup = assistantOf(storekeeper()).listTools()
                                                         .list()
                                                         .tools()
                                                         .get(3);
        assertThat(warehouseLookup.title()).isEqualTo("Lookup (" + WAREHOUSE + ")");
        assertThat(warehouseLookup.description()).isEqualTo("Reads the stock of one article by its number.");
        assertThat(warehouseLookup.inputSchema()).containsEntry("required", List.of("id"));
    }

    @Test
    void twoToolsOfTheSameNameAreBothCallableToldApartByTheApplication() {
        McpSyncClient assistant = assistantOf(storekeeper());

        CallToolResult shop = assistant.tool(SHOP + "__lookup")
                                       .arguments(Map.of("id", 7))
                                       .call();
        CallToolResult warehouse = assistant.tool(WAREHOUSE + "__lookup")
                                            .arguments(Map.of("id", 7))
                                            .call();

        assertThat(shop.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(textOf(shop)).isEqualTo(rest(storekeeper(), SHOP_REST + "/7").then()
                                                                                .statusCode(200)
                                                                                .extract()
                                                                                .asString())
                                .contains("\"application\":\"shop\"");
        assertThat(warehouse.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(textOf(warehouse)).isEqualTo(rest(storekeeper(), WAREHOUSE_REST + "/7").then()
                                                                                          .statusCode(200)
                                                                                          .extract()
                                                                                          .asString())
                                     .contains("\"application\":\"warehouse\"");
    }

    @Test
    void aCallerWithoutARoleInOneApplicationSeesNoneOfItsToolsAndKeepsTheRest() {
        McpSyncClient assistant = assistantOf(clerk());

        assertThat(names(assistant)).containsExactlyElementsOf(SHOP_TOOLS);

        CallToolResult open = assistant.tool(SHOP + "__Orders_open")
                                       .call();
        assertThat(open.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(textOf(open)).isEqualTo(rest(clerk(), SHOP_REST + "/open").then()
                                                                             .statusCode(200)
                                                                             .extract()
                                                                             .asString());

        // a definition the server did not list for this user, as a client that kept an earlier list has
        CallToolResult refused = assistant.tool(Tool.builder(WAREHOUSE + "__lookup", Map.of("type", "object"))
                                                    .build())
                                          .arguments(Map.of("id", 7))
                                          .call();
        assertThat(refused.isError()).isTrue();
        String refusedViaRest = rest(clerk(), WAREHOUSE_REST + "/7").then()
                                                                    .statusCode(403)
                                                                    .extract()
                                                                    .asString();
        assertThat(withoutRequestId(textOf(refused))).isEqualTo(withoutRequestId(refusedViaRest));
    }

    @Test
    void installingOrRemovingAnApplicationChangesTheListWithNoReconnection() {
        McpSyncClient assistant = assistantOf(storekeeper());
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                                                                                       .endpoint(GROUP)
                                                                                       .addHttpRequestCustomizer((request, method, uri,
                                                                                               body, context) -> request.setHeader(
                                                                                                       "Authorization",
                                                                                                       "Bearer " + storekeeper()))
                                                                                       .build();
        try (io.modelcontextprotocol.client.McpSyncClient earlier = io.modelcontextprotocol.client.McpClient.sync(transport)
                                                                                                            .build()) {
            earlier.initialize();
            assertThat(names(assistant)).containsExactlyElementsOf(EVERY_TOOL);
            assertThat(namesOf(earlier)).containsExactlyElementsOf(EVERY_TOOL);

            repository.removeCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + WAREHOUSE);
            synchronizationProcessor.forceProcessSynchronizers();
            await().atMost(Duration.ofSeconds(90))
                   .pollInterval(Duration.ofSeconds(1))
                   .untilAsserted(() -> assertThat(names(assistant)).containsExactlyElementsOf(SHOP_TOOLS));
            assertThat(namesOf(earlier)).containsExactlyElementsOf(SHOP_TOOLS);

            write(WAREHOUSE, "/warehouse/Stock.java", STOCK);
            synchronizationProcessor.forceProcessSynchronizers();
            await().atMost(Duration.ofSeconds(90))
                   .pollInterval(Duration.ofSeconds(1))
                   .untilAsserted(() -> assertThat(names(assistant)).containsExactlyElementsOf(EVERY_TOOL));
            assertThat(namesOf(earlier)).containsExactlyElementsOf(EVERY_TOOL);
            assertThat(textOf(assistant.tool(WAREHOUSE + "__Stock_levels")
                                       .call())).contains("\"below\":2");
        }
    }

    @Test
    void theGroupNeedsASignInAndTheApplicationsKeepTheirOwnEndpoints() {
        given().port(port)
               .contentType("application/json")
               .body("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")
               .post(GROUP)
               .then()
               .statusCode(401);

        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:" + port + GROUP + "/" + SHOP)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", "Bearer " + clerk())))
                                                                 .build();
        McpSyncClient shopOnly = McpClient.sync(transport)
                                          .build();
        assertThat(names(shopOnly)).containsExactly("Orders_open", "lookup");
        assertThat(textOf(shopOnly.tool("lookup")
                                  .arguments(Map.of("id", 7))
                                  .call())).contains("\"application\":\"shop\"");
    }

    private McpSyncClient assistantOf(String token) {
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:" + port + GROUP)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", "Bearer " + token)))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    /** The names the server lists now: the client may keep a list for as long as the server allows. */
    private static List<String> names(McpSyncClient assistant) {
        return assistant.listTools()
                        .skipCache()
                        .list()
                        .tools()
                        .stream()
                        .map(Tool::name)
                        .toList();
    }

    private static List<String> namesOf(io.modelcontextprotocol.client.McpSyncClient assistant) {
        return assistant.listTools()
                        .tools()
                        .stream()
                        .map(io.modelcontextprotocol.spec.McpSchema.Tool::name)
                        .toList();
    }

    private Response rest(String token, String path) {
        return given().port(port)
                      .auth()
                      .oauth2(token)
                      .get(path);
    }

    private static String storekeeper() {
        return identityProvider.idToken("grace", List.of(STOREKEEPER));
    }

    private static String clerk() {
        return identityProvider.idToken("bob", List.of("mcp-it-clerk"));
    }

    /** A refusal body without the id of the request it answered, which differs between two requests. */
    private static String withoutRequestId(String refusal) {
        return refusal.replaceAll("\"requestId\":\"[^\"]*\"", "");
    }

    private static String textOf(CallToolResult result) {
        assertThat(result.content()).hasSize(1);
        return ((TextContent) result.content()
                                    .get(0)).text();
    }

    private void write(String project, String path, String content) {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + project + path,
                content.getBytes(StandardCharsets.UTF_8), false, "text/x-java", true);
    }

}
