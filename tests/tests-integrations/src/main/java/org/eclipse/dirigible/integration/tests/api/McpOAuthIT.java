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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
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
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpAuthorizationErrorHandler;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;

/**
 * An assistant connects to an application's MCP endpoint by its address alone: the person signs in
 * through the deployment's own login, allows the assistant on the consent page, and the assistant
 * calls with a token of the platform (#9350).
 *
 * <p>
 * The assistant is the protocol's reference client. That client runs no authorization flow of its
 * own: on a 401 it calls the handler it was given, and the handler here does what an assistant does
 * - reads the challenge, follows the protected resource metadata to the authorization server's,
 * sends the person's browser to the authorization endpoint, and redeems the code it is answered
 * with. The browser is played too: it follows the redirects of the hosted login of the
 * {@code keycloak} profile, against the mock identity provider of {@link ExternalFrontendIT}, reads
 * what the consent page reads and posts what it posts. The assistant identifies itself by a client
 * metadata document served from this test's own loopback server, which the platform fetches.
 *
 * <p>
 * Then the refusals: the token at another application's endpoint, at the REST API of its own
 * application, and in another tenant; a connection that was ended; roles the person no longer
 * holds; and the platform's own roles, which no token passes on.
 */
@ActiveProfiles("keycloak")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class McpOAuthIT extends IntegrationTest {

    private static final String SHOP = "mcp-oauth-it";
    private static final String PAYROLL = "mcp-oauth-it-payroll";
    private static final String REST = "/services/java/" + SHOP + "/oauthshop/Orders";
    private static final String CONNECTIONS = "/services/security/mcp/connections";
    private static final String ADMINISTRATION = "/services/security/mcp/administration";
    private static final String PROPOSALS = "/services/security/mcp/proposals";
    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";

    /** The roles the hosted login of the mock identity provider signs jane in with. */
    private static final List<String> JANE = ExternalFrontendIT.DEVELOPER_GROUPS;
    private static final String READER = "it-reader";
    private static final String ACCOUNTANT = "mcp-oauth-it-accountant";

    private static final String ORDERS = """
            package oauthshop;

            import java.util.Map;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;
            import org.eclipse.dirigible.sdk.mcp.Tool;
            import org.eclipse.dirigible.sdk.security.Roles;
            import org.eclipse.dirigible.sdk.security.User;

            @Controller
            public class Orders {

                @Get("/open")
                @Tool("Lists the orders that are not delivered yet.")
                public Map<String, Object> open() {
                    return Map.of("askedBy", User.getName(), "developer", User.isInRole("DEVELOPER"), "reader",
                            User.isInRole("it-reader"));
                }

                @Get("/margins")
                @Roles("mcp-oauth-it-accountant")
                @Tool("Answers the margin of every open order.")
                public Map<String, Object> margins() {
                    return Map.of("margin", 12);
                }

                @Get("/internals")
                @Roles("DEVELOPER")
                @Tool("Answers how the orders are stored.")
                public Map<String, Object> internals() {
                    return Map.of("table", "ORDERS");
                }
            }
            """;

    private static final String SALARIES = """
            package oauthpayroll;

            import java.util.Map;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;
            import org.eclipse.dirigible.sdk.mcp.Tool;

            @Controller
            public class Salaries {

                @Get("/total")
                @Tool("Answers the total of the salaries.")
                public Map<String, Object> total() {
                    return Map.of("total", 90000);
                }
            }
            """;

    private static ExternalFrontendIT.MockIdentityProvider identityProvider;

    /** Serves the client metadata document the assistant is identified by. */
    private static HttpServer assistantSite;

    @LocalServerPort
    private int port;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private McpTenantAccessService assistantAccess;

    @BeforeAll
    static void startTheProviderAndTheAssistantsSite() throws Exception {
        identityProvider = ExternalFrontendIT.MockIdentityProvider.start();
        DirigibleConfig.MCP_OAUTH_ENABLED.setBooleanValue(true);
        // the assistant's document is served over plain http on this computer
        DirigibleConfig.MCP_OAUTH_ALLOW_LOOPBACK_CLIENTS_FOR_TESTS.setBooleanValue(true);
        assistantSite = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        assistantSite.createContext("/", McpOAuthIT::serveTheClientDocument);
        assistantSite.start();
    }

    @AfterAll
    static void stopTheProviderAndTheAssistantsSite() {
        assistantSite.stop(0);
        identityProvider.stop();
        Configuration.remove(DirigibleConfig.MCP_OAUTH_ENABLED.getKey());
        Configuration.remove(DirigibleConfig.MCP_OAUTH_ALLOW_LOOPBACK_CLIENTS_FOR_TESTS.getKey());
    }

    @DynamicPropertySource
    static void keycloakProfile(DynamicPropertyRegistry registry) {
        registry.add("DIRIGIBLE_KEYCLOAK_AUTH_SERVER_URL", () -> identityProvider.issuer());
        registry.add("DIRIGIBLE_KEYCLOAK_CLIENT_ID", () -> ExternalFrontendIT.CLIENT_ID);
        registry.add("DIRIGIBLE_KEYCLOAK_CLIENT_SECRET", () -> ExternalFrontendIT.CLIENT_SECRET);
        registry.add("DIRIGIBLE_HOST", () -> "{baseUrl}");
    }

    @BeforeEach
    void publishTheApplications() {
        // assistant access is off until a tenant turns it on (#9354)
        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                true, List.of(), "mcp-it");
        write(SHOP, "/oauthshop/Orders.java", ORDERS);
        write(PAYROLL, "/oauthpayroll/Salaries.java", SALARIES);
        synchronizationProcessor.forceProcessSynchronizers();
        String token = identityProvider.idToken("jane", JANE);
        await().atMost(Duration.ofSeconds(90))
               .pollInterval(Duration.ofSeconds(1))
               .untilAsserted(() -> {
                   assertThat(get(platform() + REST + "/open", token).statusCode()).isEqualTo(200);
                   assertThat(get(platform() + "/services/java/" + PAYROLL + "/oauthpayroll/Salaries/total", token).statusCode()).isEqualTo(
                           200);
               });
    }

    // --- the connection --------------------------------------------------------------------------

    @Test
    void anAssistantConnectsByTheAddressAloneAndCallsAsThePersonWhoSignedIn() throws Exception {
        // a browser that has never been here: the platform sends it through the deployment's own login
        Browser browser = new Browser();
        Assistant assistant = new Assistant("Reference assistant");

        McpSyncClient client = assistant.connectedTo(endpoint(SHOP), browser);
        List<Tool> tools = client.listTools()
                                 .list()
                                 .tools();

        assertThat(identityProvider.tokenRequests()).as("the person signed in at the identity provider")
                                                    .isPositive();
        // what the person was asked
        assertThat(assistant.asked.getAsJsonObject("client")
                                  .get("name")
                                  .getAsString()).isEqualTo("Reference assistant");
        assertThat(assistant.asked.getAsJsonObject("client")
                                  .get("host")
                                  .getAsString()).isEqualTo("127.0.0.1");
        assertThat(assistant.asked.get("application")
                                  .getAsString()).isEqualTo(SHOP);
        assertThat(assistant.asked.get("resource")
                                  .getAsString()).isEqualTo(endpoint(SHOP));
        assertThat(assistant.asked.get("user")
                                  .getAsString()).isEqualTo("jane");
        assertThat(assistant.asked.get("redirectsToThisComputer")
                                  .getAsBoolean()).isTrue();

        // jane is a developer of the platform and a reader of the application: the tool behind the
        // platform's role is not hers through an assistant, the others are listed by her own roles
        assertThat(tools).extracting(Tool::name)
                         .containsExactly("Orders_open");
        CallToolResult open = client.tool("Orders_open")
                                    .call();
        assertThat(open.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(textOf(open)).contains("\"askedBy\":\"jane\"")
                                .contains("\"reader\":true")
                                .contains("\"developer\":false");
        CallToolResult internals = client.tool(unlisted("Orders_internals"))
                                         .call();
        assertThat(internals.isError()).isTrue();
        assertThat(textOf(internals)).doesNotContain("ORDERS");
        // the same person, signed in to the application itself, does hold the platform's role
        String ownToken = identityProvider.idToken("jane", JANE);
        assertThat(get(platform() + REST + "/internals", ownToken).statusCode()).isEqualTo(200);
        assertThat(get(platform() + REST + "/open", ownToken).body()).contains("\"developer\":true");
    }

    @Test
    void theConsentPageIsServedToASignedInPersonOnly() throws Exception {
        Browser signedIn = browserOf("ada", List.of(READER));

        HttpResponse<String> page = signedIn.get(platform() + "/mcp-consent.html?request=none");
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("x-data=\"assistantConsent\"");
        // a request nobody made is nobody's to decide
        assertThat(signedIn.getJson(platform() + "/services/security/mcp/authorize/requests/none")
                           .statusCode()).isEqualTo(404);

        HttpResponse<String> stranger = new Browser().get(platform() + "/mcp-consent.html?request=none");
        assertThat(stranger.statusCode()).isEqualTo(302);
        assertThat(stranger.headers()
                           .firstValue("Location")
                           .orElseThrow()).contains("/oauth2/authorization/keycloak");
    }

    // --- where the token is accepted -------------------------------------------------------------

    @Test
    void aTokenOpensItsOwnApplicationsEndpointAndNothingElse() throws Exception {
        Assistant assistant = new Assistant("Shop assistant");
        assistant.signIn(endpoint(SHOP), browserOf("ada", List.of(READER)));

        // its own endpoint
        McpSyncClient client = withToken(endpoint(SHOP), assistant.accessToken);
        assertThat(client.listTools()
                         .list()
                         .tools()).extracting(Tool::name)
                                  .containsExactly("Orders_open");
        // another application's endpoint: the same answer as for a token nobody issued
        HttpResponse<String> payroll = post(endpoint(PAYROLL), assistant.accessToken, TOOLS_LIST);
        assertThat(payroll.statusCode()).isEqualTo(401);
        assertThat(challengeOf(payroll)).startsWith("Bearer error=\"invalid_token\"")
                                        .contains("resource_metadata=\"" + platform()
                                                + "/.well-known/oauth-protected-resource/services/mcp/" + PAYROLL + "\"");
        assertThat(post(endpoint(PAYROLL), "mcpat_" + "x".repeat(43), TOOLS_LIST).headers()
                                                                                 .firstValue("WWW-Authenticate")).isEqualTo(
                                                                                         payroll.headers()
                                                                                                .firstValue("WWW-Authenticate"));
        // the endpoint itself is there, for a person the deployment signs in
        McpSyncClient payrollClient = withToken(endpoint(PAYROLL), identityProvider.idToken("ada", List.of(READER)));
        assertThat(payrollClient.listTools()
                                .list()
                                .tools()).extracting(Tool::name)
                                         .containsExactly("Salaries_total");
        // the REST API of its own application: the operation the tool stands for, called directly
        assertThat(get(platform() + REST + "/open", identityProvider.idToken("ada", List.of(READER))).statusCode()).isEqualTo(200);
        assertThat(get(platform() + REST + "/open", assistant.accessToken).statusCode()).isEqualTo(401);
        assertThat(get(platform() + CONNECTIONS, assistant.accessToken).statusCode()).isEqualTo(401);
        // nor what a tool proposed for its person: an assistant reads, confirms and dismisses no proposal
        assertThat(get(platform() + PROPOSALS, assistant.accessToken).statusCode()).isEqualTo(401);
        assertThat(post(platform() + PROPOSALS + "/1/confirm", assistant.accessToken, "").statusCode()).isEqualTo(401);
        assertThat(post(platform() + PROPOSALS + "/1/dismiss", assistant.accessToken, "").statusCode()).isEqualTo(401);
        // and a refresh token is no access token
        assertThat(post(endpoint(SHOP), assistant.refreshToken, TOOLS_LIST).statusCode()).isEqualTo(401);
    }

    @Test
    void theEndpointOfEveryApplicationIsAConnectionOfItsOwn() throws Exception {
        String everyApplication = platform() + "/services/mcp";
        Assistant assistant = new Assistant("Group assistant");
        assistant.signIn(everyApplication, browserOf("ada", List.of(READER)));

        // the person was asked about every application, not about one
        assertThat(assistant.asked.get("application")
                                  .isJsonNull()).isTrue();
        assertThat(assistant.asked.get("resource")
                                  .getAsString()).isEqualTo(everyApplication);
        McpSyncClient client = withToken(everyApplication, assistant.accessToken);
        assertThat(client.listTools()
                         .list()
                         .tools()).extracting(Tool::name)
                                  .contains("mcp-oauth-it__Orders_open", "mcp-oauth-it-payroll__Salaries_total");
        // that token opens no single application's endpoint, and a single application's token not this one
        assertThat(post(endpoint(SHOP), assistant.accessToken, TOOLS_LIST).statusCode()).isEqualTo(401);
        Assistant ofTheShop = new Assistant("Shop assistant");
        ofTheShop.signIn(endpoint(SHOP), browserOf("ada", List.of(READER)));
        HttpResponse<String> refused = post(everyApplication, ofTheShop.accessToken, TOOLS_LIST);
        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(challengeOf(refused)).contains(
                "resource_metadata=\"" + platform() + "/.well-known/oauth-protected-resource/services/mcp\"");
    }

    @Test
    void aTokenIsConfinedToTheTenantItWasIssuedIn() throws Exception {
        DirigibleTestTenant other = new DirigibleTestTenant("mcp-oauth-other");
        createTenants(other);
        waitForTenantProvisioning(other);
        assistantAccess.set(other.getId(), true, List.of(), "mcp-it");
        String otherPlatform = "http://" + other.getHost() + ":" + port;
        String otherEndpoint = otherPlatform + "/services/mcp/" + SHOP;

        Assistant assistant = new Assistant("Shop assistant");
        assistant.signIn(endpoint(SHOP), browserOf("ada", List.of(READER)));

        // the same application, on the other tenant's address
        HttpResponse<String> refused = post(otherEndpoint, assistant.accessToken, TOOLS_LIST);
        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(challengeOf(refused)).startsWith("Bearer error=\"invalid_token\"")
                                        .contains("resource_metadata=\"" + otherPlatform + "/.well-known/oauth-protected-resource");
        // nor are its tokens renewed there
        JsonObject renewal = assistant.renewAt(otherPlatform + "/services/security/mcp/token");
        assertThat(renewal.get("error")
                          .getAsString()).isEqualTo("invalid_grant");

        // the other tenant issues its own: the same person connects the same assistant there
        Assistant there = new Assistant("Shop assistant");
        there.signIn(otherEndpoint, browserOf(otherPlatform, "ada", List.of(READER)));
        McpSyncClient otherClient = withToken(otherEndpoint, there.accessToken);
        assertThat(otherClient.listTools()
                              .list()
                              .tools()).extracting(Tool::name)
                                       .containsExactly("Orders_open");
        assertThat(post(endpoint(SHOP), there.accessToken, TOOLS_LIST).statusCode()).isEqualTo(401);
        // the first token was not used up by being refused elsewhere, and each tenant lists its own
        McpSyncClient client = withToken(endpoint(SHOP), assistant.accessToken);
        assertThat(client.listTools()
                         .list()
                         .tools()).isNotEmpty();
        assertThat(connectionsOf(browserOf("ada", List.of(READER)), platform())).extracting(connection -> connection.get("resource")
                                                                                                                    .getAsString())
                                                                                .contains(endpoint(SHOP))
                                                                                .doesNotContain(otherEndpoint);
        assertThat(connectionsOf(browserOf(otherPlatform, "ada", List.of(READER)), otherPlatform)).extracting(
                connection -> connection.get("resource")
                                        .getAsString())
                                                                                                  .containsExactly(otherEndpoint);
    }

    // --- the life of a connection ----------------------------------------------------------------

    @Test
    void endingAConnectionAppliesToTheNextCall() throws Exception {
        Browser browser = browserOf("grace", List.of(READER));
        Assistant assistant = new Assistant("Assistant to end");
        assistant.signIn(endpoint(SHOP), browser);
        McpSyncClient client = withToken(endpoint(SHOP), assistant.accessToken);
        assertThat(client.listTools()
                         .list()
                         .tools()).isNotEmpty();

        List<JsonObject> connections = connectionsOf(browser, platform());
        assertThat(connections).hasSize(1);
        JsonObject connection = connections.get(0);
        assertThat(connection.get("clientName")
                             .getAsString()).isEqualTo("Assistant to end");
        assertThat(connection.get("resource")
                             .getAsString()).isEqualTo(endpoint(SHOP));
        assertThat(connection.get("lastUsedAt")
                             .isJsonNull()).isFalse();
        String address = platform() + CONNECTIONS + "/" + connection.get("id")
                                                                    .getAsLong();

        // nobody else ends it
        assertThat(browserOf("ada", List.of(READER)).delete(address)
                                                    .statusCode()).isEqualTo(404);
        assertThat(browser.delete(address)
                          .statusCode()).isEqualTo(204);

        assertThat(post(endpoint(SHOP), assistant.accessToken, TOOLS_LIST).statusCode()).isEqualTo(401);
        assertThatThrownBy(() -> client.tool(unlisted("Orders_open"))
                                       .call()).isInstanceOf(RuntimeException.class);
        assertThat(assistant.renewAt(platform() + "/services/security/mcp/token")
                            .get("error")
                            .getAsString()).isEqualTo("invalid_grant");
        assertThat(connectionsOf(browser, platform())).isEmpty();
    }

    @Test
    void aRefreshTokenIsUsedOnceAndItsReplayEndsTheConnection() throws Exception {
        Assistant assistant = new Assistant("Renewing assistant");
        assistant.signIn(endpoint(SHOP), browserOf("linus", List.of(READER)));
        String firstAccess = assistant.accessToken;
        String firstRefresh = assistant.refreshToken;

        JsonObject renewed = assistant.renewAt(platform() + "/services/security/mcp/token");
        String secondAccess = renewed.get("access_token")
                                     .getAsString();
        assertThat(secondAccess).startsWith("mcpat_")
                                .isNotEqualTo(firstAccess);
        assertThat(renewed.get("refresh_token")
                          .getAsString()).isNotEqualTo(firstRefresh);
        assertThat(renewed.get("token_type")
                          .getAsString()).isEqualTo("Bearer");
        assertThat(renewed.get("expires_in")
                          .getAsLong()).isEqualTo(3600);
        McpSyncClient client = withToken(endpoint(SHOP), secondAccess);
        assertThat(client.listTools()
                         .list()
                         .tools()).isNotEmpty();

        // somebody presents the first refresh token again: one of the two holders is not the assistant
        JsonObject replay = assistant.tokenRequest(platform() + "/services/security/mcp/token",
                Map.of("grant_type", "refresh_token", "refresh_token", firstRefresh, "client_id", assistant.clientId));
        assertThat(replay.get("error")
                         .getAsString()).isEqualTo("invalid_grant");
        assertThat(post(endpoint(SHOP), secondAccess, TOOLS_LIST).statusCode()).isEqualTo(401);
    }

    @Test
    void theAssistantGivesItsConnectionUp() throws Exception {
        Assistant assistant = new Assistant("Leaving assistant");
        assistant.signIn(endpoint(SHOP), browserOf("margaret", List.of(READER)));

        HttpResponse<String> revoked = form(platform() + "/services/security/mcp/revoke",
                Map.of("token", assistant.refreshToken, "client_id", assistant.clientId));

        assertThat(revoked.statusCode()).isEqualTo(200);
        assertThat(post(endpoint(SHOP), assistant.accessToken, TOOLS_LIST).statusCode()).isEqualTo(401);
    }

    @Test
    void aCallIsMadeWithTheRolesThePersonHoldsNow() throws Exception {
        Assistant assistant = new Assistant("Accounting assistant");
        assistant.signIn(endpoint(SHOP), browserOf("alan", List.of(READER, ACCOUNTANT)));
        McpSyncClient client = withToken(endpoint(SHOP), assistant.accessToken);
        assertThat(client.listTools()
                         .list()
                         .tools()).extracting(Tool::name)
                                  .containsExactly("Orders_margins", "Orders_open");
        assertThat(textOf(client.tool("Orders_margins")
                                .call())).contains("\"margin\"");

        // the identity provider takes the role away, and alan uses the application again
        assertThat(get(platform() + REST + "/open", identityProvider.idToken("alan", List.of(READER))).statusCode()).isEqualTo(200);

        CallToolResult margins = client.tool(unlisted("Orders_margins"))
                                       .call();
        assertThat(margins.isError()).isTrue();
        assertThat(textOf(margins)).doesNotContain("\"margin\"");
        McpSyncClient reconnected = withToken(endpoint(SHOP), assistant.accessToken);
        assertThat(reconnected.listTools()
                              .list()
                              .tools()).extracting(Tool::name)
                                       .containsExactly("Orders_open");
    }

    // --- what the authorization server refuses ---------------------------------------------------

    @Test
    void theAuthorizationServerAnswersOnlyARequestItCanVerify() throws Exception {
        Browser browser = browserOf("ada", List.of(READER));
        Assistant assistant = new Assistant("Careless assistant");
        Map<String, String> sound = assistant.authorizationRequest(endpoint(SHOP));

        // an assistant nobody can identify, or an address it did not declare: nothing is sent anywhere
        assertThat(locationOf(browser, sound, "client_id", "http://127.0.0.1:" + sitePort() + "/no-such-client.json")).isEqualTo(
                "/mcp-consent.html?problem=client");
        assertThat(locationOf(browser, sound, "client_id", "https://127.0.0.1/client.json")).isEqualTo("/mcp-consent.html?problem=client");
        assertThat(locationOf(browser, sound, "redirect_uri", "https://evil.example.com/callback")).isEqualTo(
                "/mcp-consent.html?problem=redirect");

        // nor is a request the server does not take: an assistant is whoever publishes a document, so
        // a refusal is not a way from this address to the one such a document names
        String notTaken = "/mcp-consent.html?problem=request";
        assertThat(locationOf(browser, sound, "code_challenge", null)).isEqualTo(notTaken);
        assertThat(locationOf(browser, sound, "code_challenge_method", "plain")).isEqualTo(notTaken);
        assertThat(locationOf(browser, sound, "response_type", "token")).isEqualTo(notTaken);
        assertThat(locationOf(browser, sound, "resource", platform() + REST)).isEqualTo(notTaken);
        assertThat(locationOf(browser, sound, "resource", "https://elsewhere.example.com/services/mcp/" + SHOP)).isEqualTo(notTaken);
        assertThat(locationOf(browser, sound, "resource", null)).isEqualTo(notTaken);
        // an endpoint has one address: a second spelling of its name is not it
        assertThat(locationOf(browser, sound, "resource", platform() + "/services/mcp/mcp-oauth-%69t")).isEqualTo(notTaken);

        // the person says no: that, like a consent, is answered to the assistant, with its state and the
        // server's name
        String requestId = requestIdOf(locationOf(browser, sound, "state", sound.get("state")));
        String denied = browser.decide(platform(), requestId, false);
        assertThat(denied).startsWith(assistant.redirectUri + "?error=access_denied")
                          .contains("state=" + sound.get("state"))
                          .contains("iss=" + URLEncoder.encode(platform(), StandardCharsets.UTF_8));
        // and a decision is taken once
        assertThat(browser.postJson(platform() + "/services/security/mcp/authorize/requests/" + requestId, "{\"allow\":true}")
                          .statusCode()).isEqualTo(404);

        // a code is redeemed with the verifier of its challenge only, and for its own application
        String code =
                parametersOf(browser.decide(platform(), requestIdOf(locationOf(browser, sound, "state", sound.get("state"))), true)).get(
                        "code");
        Map<String, String> redemption = new LinkedHashMap<>();
        redemption.put("grant_type", "authorization_code");
        redemption.put("code", code);
        redemption.put("client_id", assistant.clientId);
        redemption.put("redirect_uri", assistant.redirectUri);
        redemption.put("code_verifier", "w".repeat(64));
        String tokenEndpoint = platform() + "/services/security/mcp/token";
        assertThat(assistant.tokenRequest(tokenEndpoint, redemption)
                            .get("error")
                            .getAsString()).isEqualTo("invalid_grant");
        redemption.put("code_verifier", assistant.verifier);
        redemption.put("resource", endpoint(PAYROLL));
        assertThat(assistant.tokenRequest(tokenEndpoint, redemption)
                            .get("error")
                            .getAsString()).isEqualTo("invalid_target");
        redemption.put("grant_type", "password");
        assertThat(assistant.tokenRequest(tokenEndpoint, redemption)
                            .get("error")
                            .getAsString()).isEqualTo("unsupported_grant_type");
    }

    @Test
    void whileTheFeatureIsOffTheEndpointOffersNoSignIn() throws Exception {
        DirigibleConfig.MCP_OAUTH_ENABLED.setBooleanValue(false);
        try {
            HttpResponse<String> unauthenticated = post(endpoint(SHOP), null, TOOLS_LIST);
            assertThat(unauthenticated.statusCode()).isEqualTo(401);
            assertThat(unauthenticated.headers()
                                      .firstValue("WWW-Authenticate")
                                      .orElse("")).doesNotContain("resource_metadata");
            assertThat(get(platform() + "/.well-known/oauth-authorization-server", null).statusCode()).isEqualTo(404);
            // the login profile's own document, as before: it names no authorization server
            assertThat(get(platform() + "/.well-known/oauth-protected-resource/services/mcp/" + SHOP, null).body()).doesNotContain(
                    "authorization_servers");
            assertThat(form(platform() + "/services/security/mcp/token", Map.of("grant_type", "refresh_token")).statusCode()).isEqualTo(
                    404);
        } finally {
            DirigibleConfig.MCP_OAUTH_ENABLED.setBooleanValue(true);
        }
    }

    // --- the administration (#9354) -------------------------------------------------------------

    @Test
    void anAdministratorListsAndEndsTheConnectionsOfTheTenant() throws Exception {
        Assistant assistant = new Assistant("Administered assistant");
        assistant.signIn(endpoint(SHOP), browserOf("edsger", List.of(READER)));
        assertThat(withToken(endpoint(SHOP), assistant.accessToken).tool("Orders_open")
                                                                   .call()
                                                                   .isError()).isNotEqualTo(Boolean.TRUE);

        Browser administrator = browserOf("root", List.of("ADMINISTRATOR"));
        HttpResponse<String> listed = administrator.getJson(platform() + ADMINISTRATION + "/connections?person=edsger");
        assertThat(listed.statusCode()).as(listed.body())
                                       .isEqualTo(200);
        JsonArray connections = JsonParser.parseString(listed.body())
                                          .getAsJsonArray();
        assertThat(connections).hasSize(1);
        JsonObject connection = connections.get(0)
                                           .getAsJsonObject();
        long id = connection.get("id")
                            .getAsLong();
        assertThat(connection.get("person")
                             .getAsString()).isEqualTo("edsger");
        assertThat(connection.get("clientName")
                             .getAsString()).isEqualTo("Administered assistant");
        assertThat(connection.get("application")
                             .getAsString()).isEqualTo(SHOP);

        // the call is recorded with the assistant and the connection that made it
        HttpResponse<String> recorded = administrator.getJson(platform() + ADMINISTRATION + "/calls?person=edsger");
        assertThat(recorded.statusCode()).as(recorded.body())
                                         .isEqualTo(200);
        JsonObject call = JsonParser.parseString(recorded.body())
                                    .getAsJsonObject()
                                    .getAsJsonArray("calls")
                                    .get(0)
                                    .getAsJsonObject();
        assertThat(call.get("signIn")
                       .getAsString()).isEqualTo("OAUTH");
        assertThat(call.get("clientName")
                       .getAsString()).isEqualTo("Administered assistant");
        assertThat(call.get("connectionId")
                       .getAsLong()).isEqualTo(id);
        assertThat(call.get("tool")
                       .getAsString()).isEqualTo("Orders_open");

        // the person administers nothing
        Browser person = browserOf("edsger", List.of(READER));
        assertThat(person.getJson(platform() + ADMINISTRATION + "/connections")
                         .statusCode()).isEqualTo(403);
        assertThat(person.delete(platform() + ADMINISTRATION + "/connections/" + id)
                         .statusCode()).isEqualTo(403);

        assertThat(administrator.delete(platform() + ADMINISTRATION + "/connections/" + id)
                                .statusCode()).isEqualTo(204);
        assertThat(post(endpoint(SHOP), assistant.accessToken, TOOLS_LIST).statusCode()).isEqualTo(401);
        assertThat(connectionsOf(person, platform())).isEmpty();
        assertThat(administrator.delete(platform() + ADMINISTRATION + "/connections/" + id)
                                .statusCode()).isEqualTo(404);
    }

    @Test
    void turningAssistantAccessOffStopsTheDiscoveryTheSignInAndEveryConnection() throws Exception {
        Browser browser = browserOf("barbara", List.of(READER));
        Assistant assistant = new Assistant("Assistant before the switch");
        assistant.signIn(endpoint(SHOP), browser);
        assertThat(post(endpoint(SHOP), assistant.accessToken, TOOLS_LIST).statusCode()).isEqualTo(200);

        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                false, List.of(), "mcp-it");
        try {
            // the connection made before the switch stops at its next call, and nothing points to a sign-in
            HttpResponse<String> stopped = post(endpoint(SHOP), assistant.accessToken, TOOLS_LIST);
            assertThat(stopped.statusCode()).isEqualTo(401);
            assertThat(stopped.headers()
                              .firstValue("WWW-Authenticate")
                              .orElse("")).doesNotContain("resource_metadata");
            assertThat(post(endpoint(SHOP), null, TOOLS_LIST).headers()
                                                             .firstValue("WWW-Authenticate")
                                                             .orElse("")).doesNotContain("resource_metadata");
            assertThat(get(platform() + "/.well-known/oauth-protected-resource/services/mcp/" + SHOP, null).statusCode()).isEqualTo(404);
            assertThat(get(platform() + "/.well-known/oauth-protected-resource/services/mcp", null).statusCode()).isEqualTo(404);
            assertThat(get(platform() + "/.well-known/oauth-authorization-server", null).statusCode()).isEqualTo(404);
            // an authorization asked for anyway is answered with the reason, on the consent page
            HttpResponse<String> authorize = browser.get(platform() + "/services/security/mcp/authorize?client_id=x");
            assertThat(authorize.statusCode()).isEqualTo(302);
            assertThat(authorize.headers()
                                .firstValue("Location")
                                .orElseThrow()).contains("problem=off");
            // and the connection is not renewed
            assertThat(assistant.renewAt(platform() + "/services/security/mcp/token")
                                .get("error")
                                .getAsString()).isEqualTo("invalid_grant");
        } finally {
            assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                                   .getId(),
                    true, List.of(), "mcp-it");
        }
        // on again, the connection stays ended: the person connects anew
        assertThat(post(endpoint(SHOP), assistant.accessToken, TOOLS_LIST).statusCode()).isEqualTo(401);
        assertThat(connectionsOf(browser, platform())).isEmpty();
    }

    // --- the assistant ---------------------------------------------------------------------------

    /**
     * An assistant: a public client identified by the address of its metadata document, which signs its
     * user in when the endpoint asks for it.
     */
    private static final class Assistant {

        private final String clientId;
        private final String redirectUri = "http://127.0.0.1:" + sitePort() + "/callback";
        private final String verifier = random() + random();
        private volatile String accessToken;
        private volatile String refreshToken;
        /** What the consent page showed the person. */
        private volatile JsonObject asked;

        Assistant(String name) {
            this.clientId = "http://127.0.0.1:" + sitePort() + "/clients/" + URLEncoder.encode(name, StandardCharsets.UTF_8)
                                                                                       .replace("+", "%20")
                    + ".json";
        }

        /** The reference client, given the address of the endpoint and nothing else. */
        McpSyncClient connectedTo(String endpoint, Browser browser) {
            HttpClientMcpTransport transport = HttpClientMcpTransport.builder(endpoint)
                                                                     .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                                                             (request, headers, context) -> {
                                                                                 if (accessToken != null) {
                                                                                     headers.set("Authorization", "Bearer " + accessToken);
                                                                                 }
                                                                             }))
                                                                     .authorizationErrorHandler(McpHttpAuthorizationErrorHandler.fromSync(
                                                                             (request, response, context) -> {
                                                                                 if (response.statusCode() != 401 || accessToken != null) {
                                                                                     return false;
                                                                                 }
                                                                                 signIn(request.uri()
                                                                                               .toString(),
                                                                                         response.headers()
                                                                                                 .firstValue("WWW-Authenticate")
                                                                                                 .orElseThrow(),
                                                                                         browser);
                                                                                 return true;
                                                                             }))
                                                                     .build();
            return McpClient.sync(transport)
                            .build();
        }

        /** Calls the endpoint as a client without a token does, and follows what it is answered. */
        void signIn(String endpoint, Browser browser) {
            HttpResponse<String> unauthenticated = post(endpoint, null, TOOLS_LIST);
            assertThat(unauthenticated.statusCode()).isEqualTo(401);
            signIn(endpoint, challengeOf(unauthenticated), browser);
        }

        private void signIn(String endpoint, String challenge, Browser browser) {
            // 1. the challenge names the endpoint's protected resource metadata
            Matcher metadataAddress = Pattern.compile("resource_metadata=\"([^\"]+)\"")
                                             .matcher(challenge);
            assertThat(metadataAddress.find()).as(challenge)
                                              .isTrue();
            JsonObject resource = json(get(metadataAddress.group(1), null));
            assertThat(resource.get("resource")
                               .getAsString()).isEqualTo(endpoint);
            String issuer = resource.getAsJsonArray("authorization_servers")
                                    .get(0)
                                    .getAsString();
            // 2. which names the authorization server, whose own metadata says how it is asked
            JsonObject server = json(get(issuer + "/.well-known/oauth-authorization-server", null));
            assertThat(server.get("issuer")
                             .getAsString()).isEqualTo(issuer);
            assertThat(server.get("client_id_metadata_document_supported")
                             .getAsBoolean()).isTrue();
            assertThat(server.getAsJsonArray("code_challenge_methods_supported")
                             .toString()).contains("S256");
            // 3. the person's browser goes there, signs in and is asked
            Map<String, String> request = authorizationRequest(endpoint);
            String consent = browser.navigate(server.get("authorization_endpoint")
                                                    .getAsString()
                    + "?" + encoded(request));
            String requestId = requestIdOf(consent);
            String origin = issuer;
            asked = json(browser.getJson(origin + "/services/security/mcp/authorize/requests/" + requestId));
            // 4. and comes back with a code, the assistant's own state and the server's name
            Map<String, String> answer = parametersOf(browser.decide(origin, requestId, true));
            assertThat(answer.get("state")).isEqualTo(request.get("state"));
            assertThat(answer.get("iss")).isEqualTo(issuer);
            // 5. which the assistant redeems
            Map<String, String> redemption = new LinkedHashMap<>();
            redemption.put("grant_type", "authorization_code");
            redemption.put("code", answer.get("code"));
            redemption.put("client_id", clientId);
            redemption.put("redirect_uri", redirectUri);
            redemption.put("code_verifier", verifier);
            redemption.put("resource", endpoint);
            JsonObject tokens = tokenRequest(server.get("token_endpoint")
                                                   .getAsString(),
                    redemption);
            assertThat(tokens.has("access_token")).as(tokens.toString())
                                                  .isTrue();
            accessToken = tokens.get("access_token")
                                .getAsString();
            refreshToken = tokens.get("refresh_token")
                                 .getAsString();
        }

        Map<String, String> authorizationRequest(String endpoint) {
            Map<String, String> request = new LinkedHashMap<>();
            request.put("response_type", "code");
            request.put("client_id", clientId);
            request.put("redirect_uri", redirectUri);
            request.put("code_challenge", s256(verifier));
            request.put("code_challenge_method", "S256");
            request.put("state", random());
            request.put("resource", endpoint);
            return request;
        }

        /** Renews the tokens, and keeps the new ones when it is given any. */
        JsonObject renewAt(String tokenEndpoint) {
            JsonObject answer = tokenRequest(tokenEndpoint,
                    Map.of("grant_type", "refresh_token", "refresh_token", refreshToken, "client_id", clientId));
            if (answer.has("access_token")) {
                accessToken = answer.get("access_token")
                                    .getAsString();
                refreshToken = answer.get("refresh_token")
                                     .getAsString();
            }
            return answer;
        }

        JsonObject tokenRequest(String tokenEndpoint, Map<String, String> parameters) {
            HttpResponse<String> response = form(tokenEndpoint, parameters);
            assertThat(response.headers()
                               .firstValue("Cache-Control")
                               .orElse("")).contains("no-store");
            return json(response);
        }
    }

    /**
     * The person's browser: it keeps the session cookie, follows the platform's redirects and those of
     * the identity provider, and stops where a page would be shown or the platform is left.
     */
    private static final class Browser {

        private String session;

        /** A navigation: what the address bar or a redirect makes the browser ask for. */
        HttpResponse<String> get(String address) {
            return send(HttpRequest.newBuilder(URI.create(address))
                                   .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                                   .header("Sec-Fetch-Mode", "navigate")
                                   .GET());
        }

        /** A call a page's script makes. */
        HttpResponse<String> getJson(String address) {
            return send(HttpRequest.newBuilder(URI.create(address))
                                   .header("Accept", "application/json")
                                   .header("X-Requested-With", "XMLHttpRequest")
                                   .GET());
        }

        HttpResponse<String> delete(String address) {
            return send(HttpRequest.newBuilder(URI.create(address))
                                   .DELETE());
        }

        HttpResponse<String> postJson(String address, String body) {
            return send(HttpRequest.newBuilder(URI.create(address))
                                   .header("Content-Type", "application/json")
                                   .header("Accept", "application/json")
                                   .POST(HttpRequest.BodyPublishers.ofString(body)));
        }

        /** Posts the person's decision as the consent page does. */
        String decide(String origin, String requestId, boolean allow) {
            HttpResponse<String> decided =
                    postJson(origin + "/services/security/mcp/authorize/requests/" + requestId, "{\"allow\":" + allow + "}");
            assertThat(decided.statusCode()).as(decided.body())
                                            .isEqualTo(200);
            return json(decided).get("redirect")
                                .getAsString();
        }

        /**
         * Opens an address and follows it to the consent page.
         *
         * @return the address of the consent page, with the request it asks about
         */
        String navigate(String address) {
            String next = address;
            for (int hop = 0; hop < 12; hop++) {
                if (next.startsWith(identityProvider.issuer())) {
                    // the identity provider signs the person in and sends the browser back
                    next = providerRedirect(next);
                    continue;
                }
                HttpResponse<String> response = get(next);
                if (response.statusCode() != 302) {
                    throw new AssertionError(
                            "Expected a redirect from " + next + " but got " + response.statusCode() + ": " + response.body());
                }
                String location = response.headers()
                                          .firstValue("Location")
                                          .orElseThrow();
                next = URI.create(next)
                          .resolve(location)
                          .toString();
                if (URI.create(next)
                       .getPath()
                       .equals("/mcp-consent.html")) {
                    assertThat(get(next).statusCode()).isEqualTo(200);
                    return next;
                }
            }
            throw new AssertionError("The browser was never sent to the consent page; it stopped at " + next);
        }

        private String providerRedirect(String address) {
            try {
                return identityProvider.authorize(address);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            } catch (InterruptedException e) {
                Thread.currentThread()
                      .interrupt();
                throw new IllegalStateException(e);
            }
        }

        private HttpResponse<String> send(HttpRequest.Builder request) {
            if (session != null) {
                request.header("Cookie", "JSESSIONID=" + session);
            }
            HttpResponse<String> response = McpOAuthIT.send(request.build());
            for (String cookie : response.headers()
                                         .allValues("Set-Cookie")) {
                if (cookie.startsWith("JSESSIONID=")) {
                    session = cookie.substring("JSESSIONID=".length(), cookie.contains(";") ? cookie.indexOf(';') : cookie.length());
                }
            }
            return response;
        }
    }

    /** A browser whose person is already signed in on the default tenant's address. */
    private Browser browserOf(String user, List<String> groups) {
        return browserOf(platform(), user, groups);
    }

    /** A browser whose person is already signed in: the session a page of the platform carries. */
    private Browser browserOf(String origin, String user, List<String> groups) {
        Browser browser = new Browser();
        HttpResponse<String> exchanged = browser.send(HttpRequest.newBuilder(URI.create(origin + "/login/token"))
                                                                 .header("Authorization",
                                                                         "Bearer " + identityProvider.idToken(user, groups))
                                                                 .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(browser.session).as("the exchange answers with the session cookie: " + exchanged.statusCode() + " " + exchanged.body())
                                   .isNotNull();
        return browser;
    }

    private List<JsonObject> connectionsOf(Browser browser, String origin) {
        HttpResponse<String> listed = browser.getJson(origin + CONNECTIONS);
        assertThat(listed.statusCode()).as(listed.body())
                                       .isEqualTo(200);
        List<JsonObject> connections = new ArrayList<>();
        JsonArray array = JsonParser.parseString(listed.body())
                                    .getAsJsonArray();
        array.forEach(connection -> connections.add(connection.getAsJsonObject()));
        return connections;
    }

    /** Where the authorization endpoint sends the browser for a request with one parameter changed. */
    private String locationOf(Browser browser, Map<String, String> sound, String name, String value) {
        Map<String, String> request = new LinkedHashMap<>(sound);
        if (value == null) {
            request.remove(name);
        } else {
            request.put(name, value);
        }
        HttpResponse<String> response = browser.get(platform() + "/services/security/mcp/authorize?" + encoded(request));
        assertThat(response.statusCode()).as(response.body())
                                         .isEqualTo(302);
        return response.headers()
                       .firstValue("Location")
                       .orElseThrow();
    }

    // --- plumbing --------------------------------------------------------------------------------

    private McpSyncClient withToken(String endpoint, String token) {
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder(endpoint)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", "Bearer " + token)))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    private String platform() {
        return "http://localhost:" + port;
    }

    private String endpoint(String project) {
        return platform() + "/services/mcp/" + project;
    }

    private static int sitePort() {
        return assistantSite.getAddress()
                            .getPort();
    }

    private static HttpResponse<String> get(String address, String bearer) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(address))
                                                 .GET();
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return send(request.build());
    }

    private static HttpResponse<String> post(String address, String bearer, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(address))
                                                 .header("Content-Type", "application/json")
                                                 .header("Accept", "application/json, text/event-stream")
                                                 .POST(HttpRequest.BodyPublishers.ofString(body));
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return send(request.build());
    }

    private static HttpResponse<String> form(String address, Map<String, String> parameters) {
        return send(HttpRequest.newBuilder(URI.create(address))
                               .header("Content-Type", "application/x-www-form-urlencoded")
                               .POST(HttpRequest.BodyPublishers.ofString(encoded(parameters)))
                               .build());
    }

    private static HttpResponse<String> send(HttpRequest request) {
        try {
            return HttpClient.newBuilder()
                             .followRedirects(HttpClient.Redirect.NEVER)
                             .build()
                             .send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String challengeOf(HttpResponse<String> response) {
        return response.headers()
                       .firstValue("WWW-Authenticate")
                       .orElseThrow();
    }

    private static JsonObject json(HttpResponse<String> response) {
        assertThat(response.body()).as("status " + response.statusCode())
                                   .startsWith("{");
        return JsonParser.parseString(response.body())
                         .getAsJsonObject();
    }

    private static String requestIdOf(String consentAddress) {
        assertThat(consentAddress).contains("/mcp-consent.html?request=");
        return consentAddress.substring(consentAddress.indexOf("request=") + "request=".length());
    }

    private static Map<String, String> parametersOf(String address) {
        Map<String, String> parameters = new LinkedHashMap<>();
        for (String pair : URI.create(address)
                              .getRawQuery()
                              .split("&")) {
            int separator = pair.indexOf('=');
            parameters.put(URLDecoder.decode(pair.substring(0, separator), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(separator + 1), StandardCharsets.UTF_8));
        }
        return parameters;
    }

    private static String encoded(Map<String, String> parameters) {
        StringBuilder encoded = new StringBuilder();
        parameters.forEach((name, value) -> encoded.append(encoded.isEmpty() ? "" : "&")
                                                   .append(URLEncoder.encode(name, StandardCharsets.UTF_8))
                                                   .append('=')
                                                   .append(URLEncoder.encode(value, StandardCharsets.UTF_8)));
        return encoded.toString();
    }

    private static String random() {
        return UUID.randomUUID()
                   .toString()
                   .replace("-", "");
    }

    private static String s256(String verifier) {
        try {
            return Base64.getUrlEncoder()
                         .withoutPadding()
                         .encodeToString(MessageDigest.getInstance("SHA-256")
                                                      .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The assistant's site: a client metadata document under {@code /clients/<name>.json}, which names
     * itself by the address it is served from.
     */
    private static void serveTheClientDocument(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI()
                              .getRawPath();
        if (!path.startsWith("/clients/")) {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
            return;
        }
        String name = URLDecoder.decode(path.substring("/clients/".length(), path.length() - ".json".length()), StandardCharsets.UTF_8);
        String site = "http://127.0.0.1:" + sitePort();
        JsonObject document = new JsonObject();
        document.addProperty("client_id", site + path);
        document.addProperty("client_name", name);
        JsonArray redirects = new JsonArray();
        redirects.add(site + "/callback");
        document.add("redirect_uris", redirects);
        document.addProperty("token_endpoint_auth_method", "none");
        byte[] body = document.toString()
                              .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders()
                .add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private void write(String project, String path, String content) {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + project + path,
                content.getBytes(StandardCharsets.UTF_8), false, "text/x-java", true);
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
}
