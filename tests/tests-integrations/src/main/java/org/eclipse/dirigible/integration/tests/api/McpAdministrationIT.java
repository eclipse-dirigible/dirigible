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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;

/**
 * The administration of assistant access (#9354), driven by the protocol's reference client on both
 * MCP addresses - the endpoint of one application and the endpoint of every application - in two
 * tenants: the default one, where assistant access is on, and a second one where it was never
 * turned on.
 *
 * <p>
 * The client signs in with a bearer token of the mock identity provider under the {@code keycloak}
 * profile: the deployment's own sign-in. The platform's own OAuth tokens are covered by
 * {@link McpOAuthIT}.
 */
@ActiveProfiles("keycloak")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class McpAdministrationIT extends IntegrationTest {

    private static final String SHOP = "mcp-admin-shop";
    private static final String REST = "/services/java/" + SHOP + "/adminshop/Orders";
    private static final String ACCESS = "/services/security/mcp/access";
    private static final String CALLS = "/services/security/mcp/administration/calls";
    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
    private static final String READER = "it-reader";
    private static final String ADMINISTRATOR = "ADMINISTRATOR";

    private static final String ORDERS = """
            package adminshop;

            import java.util.Map;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;
            import org.eclipse.dirigible.sdk.mcp.Tool;

            @Controller
            public class Orders {

                @Get("/open")
                @Tool("Lists the orders that are not delivered yet.")
                public Map<String, Object> open() {
                    return Map.of("open", 4, "note", "x".repeat(200));
                }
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
    void publishTheApplicationAndTurnAssistantsOn() {
        assistantAccess.set(defaultTenant(), true, List.of(), "mcp-it");
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + SHOP + "/adminshop/Orders.java",
                ORDERS.getBytes(StandardCharsets.UTF_8), false, "text/x-java", true);
        synchronizationProcessor.forceProcessSynchronizers();
        String token = token("ada", READER);
        await().atMost(Duration.ofSeconds(90))
               .pollInterval(Duration.ofSeconds(1))
               .untilAsserted(() -> assertThat(get(platform() + REST + "/open", token).statusCode()).isEqualTo(200));
    }

    @AfterEach
    void restoreTheLimits() {
        Configuration.remove(DirigibleConfig.MCP_CALLS_PER_PERSON_PER_MINUTE.getKey());
        Configuration.remove(DirigibleConfig.MCP_MAX_RESULT_BYTES.getKey());
    }

    // --- the switch ------------------------------------------------------------------------------

    @Test
    void aTenantWhoseAssistantAccessIsOffAnswersNothingOnEitherAddress() throws Exception {
        DirigibleTestTenant other = new DirigibleTestTenant("mcp-admin-off");
        createTenants(other);
        waitForTenantProvisioning(other);
        String otherPlatform = "http://" + other.getHost() + ":" + port;
        String token = token("ada", READER);

        // the same application and the same person, in a tenant that never turned assistants on
        for (String endpoint : List.of(otherPlatform + "/services/mcp/" + SHOP, otherPlatform + "/services/mcp")) {
            HttpResponse<String> answer = post(endpoint, token, TOOLS_LIST);
            assertThat(answer.statusCode()).as(endpoint)
                                           .isEqualTo(404);
            assertThat(answer.body()).as(endpoint)
                                     .doesNotContain("Orders_open");
        }
        // the application itself is there, for the person signed in to it
        assertThat(get(otherPlatform + REST + "/open", token).statusCode()).isEqualTo(200);
        // and the tenant where it is on answers on both addresses
        assertThat(names(assistant(endpoint(SHOP), token))).containsExactly("Orders_open");
        assertThat(names(assistant(platform() + "/services/mcp", token))).contains(SHOP + "__Orders_open");

        // turning the default tenant off stops both of its addresses at the next request
        assertThat(put(platform() + ACCESS, token("root", ADMINISTRATOR), "{\"enabled\":false}").statusCode()).isEqualTo(200);
        assertThat(post(endpoint(SHOP), token, TOOLS_LIST).statusCode()).isEqualTo(404);
        assertThat(post(platform() + "/services/mcp", token, TOOLS_LIST).statusCode()).isEqualTo(404);
        // and on again
        assertThat(put(platform() + ACCESS, token("root", ADMINISTRATOR), "{\"enabled\":true}").statusCode()).isEqualTo(200);
        assertThat(post(endpoint(SHOP), token, TOOLS_LIST).statusCode()).isEqualTo(200);
    }

    @Test
    void onlyThePeopleWhoAdministerItChangeTheSwitch() throws Exception {
        HttpResponse<String> read = get(platform() + ACCESS, token("ada", READER));
        assertThat(read.statusCode()).isEqualTo(200);
        JsonObject access = JsonParser.parseString(read.body())
                                      .getAsJsonObject();
        assertThat(access.get("enabled")
                         .getAsBoolean()).isTrue();
        assertThat(access.get("admitted")
                         .getAsBoolean()).isTrue();
        assertThat(access.get("canManage")
                         .getAsBoolean()).isFalse();
        assertThat(access.has("limits")).isFalse();

        assertThat(put(platform() + ACCESS, token("ada", READER), "{\"enabled\":false}").statusCode()).isEqualTo(403);
        HttpResponse<String> refused = put(platform() + ACCESS, token("root", ADMINISTRATOR), "{\"roles\":[]}");
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("\"messageKey\":\"application-core:refusals.mcp.enabledRequired\"")
                                  .contains("\"field\":\"enabled\"");
    }

    @Test
    void aTenantLimitedToARoleTellsEveryoneElseWhy() throws Exception {
        assertThat(put(platform() + ACCESS, token("root", ADMINISTRATOR),
                "{\"enabled\":true,\"roles\":[\"mcp-it-analyst\"]}").statusCode()).isEqualTo(200);
        try {
            for (String endpoint : List.of(endpoint(SHOP), platform() + "/services/mcp")) {
                HttpResponse<String> refused = post(endpoint, token("ada", READER), TOOLS_LIST);
                assertThat(refused.statusCode()).as(endpoint)
                                                .isEqualTo(403);
                JsonObject error = JsonParser.parseString(refused.body())
                                             .getAsJsonObject()
                                             .getAsJsonObject("error");
                assertThat(error.get("code")
                                .getAsInt()).isEqualTo(-32001);
                assertThat(error.get("message")
                                .getAsString()).startsWith("Assistants may be used in this tenant only by people holding");
            }
            assertThat(names(assistant(endpoint(SHOP), token("ann", "mcp-it-analyst", READER)))).containsExactly("Orders_open");
        } finally {
            assistantAccess.set(defaultTenant(), true, List.of(), "mcp-it");
        }
    }

    @Test
    void aChangeThatNamesNoRolesKeepsTheRolesTheTenantIsLimitedTo() throws Exception {
        String root = token("root", ADMINISTRATOR);
        assertThat(put(platform() + ACCESS, root, "{\"enabled\":true,\"roles\":[\"mcp-it-analyst\"]}").statusCode()).isEqualTo(200);
        try {
            // off and on again, as a client that only knows the switch sends it
            assertThat(put(platform() + ACCESS, root, "{\"enabled\":false}").statusCode()).isEqualTo(200);
            HttpResponse<String> on = put(platform() + ACCESS, root, "{\"enabled\":true}");
            assertThat(on.statusCode()).isEqualTo(200);
            assertThat(JsonParser.parseString(on.body())
                                 .getAsJsonObject()
                                 .getAsJsonArray("roles")).extracting(role -> role.getAsString())
                                                          .containsExactly("mcp-it-analyst");
            assertThat(post(endpoint(SHOP), token("ada", READER), TOOLS_LIST).statusCode()).isEqualTo(403);
            // a null is not a list either
            assertThat(put(platform() + ACCESS, root, "{\"enabled\":true,\"roles\":null}").statusCode()).isEqualTo(200);
            assertThat(post(endpoint(SHOP), token("ada", READER), TOOLS_LIST).statusCode()).isEqualTo(403);

            // only the explicit empty list lifts the roles
            assertThat(put(platform() + ACCESS, root, "{\"enabled\":true,\"roles\":[]}").statusCode()).isEqualTo(200);
            assertThat(post(endpoint(SHOP), token("ada", READER), TOOLS_LIST).statusCode()).isEqualTo(200);
        } finally {
            assistantAccess.set(defaultTenant(), true, List.of(), "mcp-it");
        }
    }

    // --- the record and the limits ---------------------------------------------------------------

    @Test
    void anAdministratorReadsTheCallsOfAPersonAndOfAnApplication() throws Exception {
        String token = token("grace", READER);
        assertThat(textOf(assistant(endpoint(SHOP), token).tool("Orders_open")
                                                          .call())).contains("\"open\":4");
        assertThat(textOf(assistant(platform() + "/services/mcp", token).tool(SHOP + "__Orders_open")
                                                                        .call())).contains("\"open\":4");

        List<JsonObject> ofGrace = calls("?person=grace");
        assertThat(ofGrace).hasSize(2);
        assertThat(ofGrace).allSatisfy(call -> {
            assertThat(call.get("person")
                           .getAsString()).isEqualTo("grace");
            assertThat(call.get("application")
                           .getAsString()).isEqualTo(SHOP);
            // the tool by the name the assistant called it, which on the endpoint of every application names it
            assertThat(call.get("tool")
                           .getAsString()).isEqualTo(
                                   call.get("groupEndpoint")
                                       .getAsBoolean() ? SHOP + "__Orders_open" : "Orders_open");
            assertThat(call.get("outcome")
                           .getAsString()).isEqualTo("OK");
            assertThat(call.get("signIn")
                           .getAsString()).isEqualTo("BEARER");
            assertThat(call.get("resultBytes")
                           .getAsLong()).isPositive();
        });
        // the newest first: the call to the endpoint of every application
        assertThat(ofGrace.get(0)
                          .get("groupEndpoint")
                          .getAsBoolean()).isTrue();
        assertThat(ofGrace.get(1)
                          .get("groupEndpoint")
                          .getAsBoolean()).isFalse();
        assertThat(calls("?application=" + SHOP)).extracting(call -> call.get("person")
                                                                         .getAsString())
                                                 .contains("grace");
        assertThat(calls("?application=no-such-application")).isEmpty();

        // the record is the administrators', not the person's
        assertThat(get(platform() + CALLS, token).statusCode()).isEqualTo(403);
    }

    @Test
    void aCallOverTheLimitsIsRefusedWithWhatTheAssistantCanTellThePerson() throws Exception {
        McpSyncClient assistant = assistant(endpoint(SHOP), token("linus", READER));

        // the result is larger than a result may be: the call is made, its result withheld
        DirigibleConfig.MCP_MAX_RESULT_BYTES.setIntValue(64);
        CallToolResult tooLarge = assistant.tool("Orders_open")
                                           .call();
        assertThat(tooLarge.isError()).isTrue();
        assertThat(textOf(tooLarge)).startsWith("The result of this tool is")
                                    .contains("Ask for less")
                                    .doesNotContain("\"open\"");
        Configuration.remove(DirigibleConfig.MCP_MAX_RESULT_BYTES.getKey());

        // more calls a minute than a person may make: the call is not made
        DirigibleConfig.MCP_CALLS_PER_PERSON_PER_MINUTE.setIntValue(2);
        assertThat(assistant.tool("Orders_open")
                            .call()
                            .isError()).isNotEqualTo(Boolean.TRUE);
        CallToolResult tooMany = assistant.tool("Orders_open")
                                          .call();
        assertThat(tooMany.isError()).isTrue();
        assertThat(textOf(tooMany)).startsWith("Too many tool calls: at most 2 a minute");
        // the person's limit is the person's: another person still calls
        assertThat(assistant(platform() + "/services/mcp", token("margaret", READER)).tool(SHOP + "__Orders_open")
                                                                                     .call()
                                                                                     .isError()).isNotEqualTo(Boolean.TRUE);

        assertThat(calls("?person=linus")).extracting(call -> call.get("outcome")
                                                                  .getAsString())
                                          .containsExactly("RATE_LIMITED", "OK", "TOO_LARGE");
    }

    @Test
    void aCallOfAToolThatDoesNotExistCountsAgainstTheLimitAndRefusedCallsDoNotGrowTheRecord() throws Exception {
        String token = token("dennis", READER);
        DirigibleConfig.MCP_CALLS_PER_PERSON_PER_MINUTE.setIntValue(2);

        for (String name : List.of("no_such_tool", "nor'this, one")) {
            HttpResponse<String> unknown = post(endpoint(SHOP), token, toolCall(name));
            assertThat(unknown.body()).contains("\"code\":-32602")
                                      .contains("Unknown tool");
        }
        // the limit is used up by calls that named no tool: the next one is refused, whatever it names
        for (String name : List.of("no_such_tool", "another_one", "Orders_open", "a_fourth")) {
            HttpResponse<String> refused = post(endpoint(SHOP), token, toolCall(name));
            assertThat(refused.body()).as(name)
                                      .contains("Too many tool calls: at most 2 a minute")
                                      .contains("\"isError\":true")
                                      .doesNotContain("Unknown tool");
        }

        // the four refused calls are one row of the record
        assertThat(calls("?person=dennis")).extracting(call -> call.get("outcome")
                                                                   .getAsString())
                                           .containsExactly("RATE_LIMITED", "UNKNOWN_TOOL", "UNKNOWN_TOOL");
    }

    // --- plumbing --------------------------------------------------------------------------------

    private static String toolCall(String name) {
        JsonObject params = new JsonObject();
        params.addProperty("name", name);
        JsonObject call = new JsonObject();
        call.addProperty("jsonrpc", "2.0");
        call.addProperty("id", 7);
        call.addProperty("method", "tools/call");
        call.add("params", params);
        return call.toString();
    }

    private List<JsonObject> calls(String query) throws Exception {
        HttpResponse<String> read = get(platform() + CALLS + query, token("root", ADMINISTRATOR));
        assertThat(read.statusCode()).as(read.body())
                                     .isEqualTo(200);
        JsonArray array = JsonParser.parseString(read.body())
                                    .getAsJsonObject()
                                    .getAsJsonArray("calls");
        List<JsonObject> calls = new ArrayList<>();
        array.forEach(call -> calls.add(call.getAsJsonObject()));
        return calls;
    }

    private static McpSyncClient assistant(String endpoint, String token) {
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder(endpoint)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", "Bearer " + token)))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    private static List<String> names(McpSyncClient assistant) {
        return assistant.listTools()
                        .skipCache()
                        .list()
                        .tools()
                        .stream()
                        .map(Tool::name)
                        .toList();
    }

    private static String textOf(CallToolResult result) {
        assertThat(result.content()).hasSize(1);
        return ((TextContent) result.content()
                                    .get(0)).text();
    }

    private static String token(String user, String... groups) {
        return identityProvider.idToken(user, List.of(groups));
    }

    private static String defaultTenant() {
        return DirigibleTestTenant.createDefaultTenant()
                                  .getId();
    }

    private String platform() {
        return "http://localhost:" + port;
    }

    private String endpoint(String project) {
        return platform() + "/services/mcp/" + project;
    }

    private static HttpResponse<String> get(String address, String bearer) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(address))
                               .header("Authorization", "Bearer " + bearer)
                               .header("Accept", "application/json")
                               .GET());
    }

    private static HttpResponse<String> post(String address, String bearer, String body) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(address))
                               .header("Authorization", "Bearer " + bearer)
                               .header("Content-Type", "application/json")
                               .header("Accept", "application/json, text/event-stream")
                               .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private static HttpResponse<String> put(String address, String bearer, String body) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(address))
                               .header("Authorization", "Bearer " + bearer)
                               .header("Content-Type", "application/json")
                               .header("Accept", "application/json")
                               .PUT(HttpRequest.BodyPublishers.ofString(body)));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
