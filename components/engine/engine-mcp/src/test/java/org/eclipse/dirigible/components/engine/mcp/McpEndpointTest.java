/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.dirigible.components.security.domain.Access;
import org.eclipse.dirigible.components.security.filter.SecurityFilter;
import org.eclipse.dirigible.components.security.verifier.AccessVerifier;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.controller.ControllerClassConsumer;
import org.eclipse.dirigible.engine.java.controller.ControllerInvoker;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.runtime.ClientBeansHolder;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.PathParam;
import org.eclipse.dirigible.sdk.http.Delete;
import org.eclipse.dirigible.sdk.http.QueryParam;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.eclipse.dirigible.sdk.security.Roles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The endpoint with everything behind it that decides an answer: the real router, the real
 * controller invoker and the real access decision of the security filter. Only the access
 * constraints are given, in place of the ones the security synchronizer would read from a project.
 */
class McpEndpointTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String ENDPOINT = "/services/mcp/shop";

    private static final String MODERN_META =
            "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\",\"io.modelcontextprotocol/clientCapabilities\":{}}";

    private final AccessVerifier accessVerifier = mock(AccessVerifier.class);

    private final List<String> roles = new ArrayList<>();

    private MockMvc mvc;

    @BeforeEach
    void publishTheShop() {
        ControllerRouter router = new ControllerRouter();
        ComponentContainer container = new ComponentContainer(new ClientBeansHolder());
        LoadedClass orders = new LoadedClass("shop", Orders.class.getName(), Orders.class, Orders.class.getClassLoader());
        container.rebuild(List.of(orders));
        new ControllerClassConsumer(router, Optional.empty(), container).onClassLoaded(orders);

        StaticListableBeanFactory noBeans = new StaticListableBeanFactory();
        ControllerInvoker invoker =
                new ControllerInvoker(noBeans.getBeanProvider(ObjectMapper.class), noBeans.getBeanProvider(RefusalMessages.class));
        ToolCallGuard guard = PassingGuard.create();
        ToolCaller caller = new ToolCaller(router, invoker, new SecurityFilter(accessVerifier));
        mvc = MockMvcBuilders.standaloneSetup(
                new McpEndpoint(new McpServer(new ToolCatalogue(router), caller, mock(ToolProposer.class), guard), guard))
                             .build();
    }

    @Test
    void discoveryNamesTheRevisionsAndThatTheApplicationHasTools() throws Exception {
        JsonNode result = result(modern("server/discover", "", null));

        assertEquals("complete", result.get("resultType")
                                       .asString());
        assertEquals("2026-07-28", result.get("supportedVersions")
                                         .get(0)
                                         .asString());
        assertTrue(result.get("capabilities")
                         .has("tools"));
        assertEquals("shop", result.get("_meta")
                                   .get("io.modelcontextprotocol/serverInfo")
                                   .get("name")
                                   .asString());
        assertEquals("private", result.get("cacheScope")
                                      .asString());
    }

    @Test
    void theListHoldsTheReadOperationsThatWereOptedInAndNothingElse() throws Exception {
        roles.add("Accountant");

        JsonNode tools = result(modern("tools/list", "", null)).get("tools");

        assertEquals(List.of("Orders_margins", "Orders_open", "order_by_id"), names(tools));
        JsonNode byId = tools.get(2);
        assertEquals("Reads one order by its number.", byId.get("description")
                                                           .asString());
        assertEquals("integer", byId.get("inputSchema")
                                    .get("properties")
                                    .get("id")
                                    .get("type")
                                    .asString());
        assertEquals("id", byId.get("inputSchema")
                               .get("required")
                               .get(0)
                               .asString());
        assertFalse(byId.get("inputSchema")
                        .get("additionalProperties")
                        .asBoolean());
        assertEquals("Order by id", byId.get("title")
                                        .asString());
        assertEquals("Order by id", byId.get("annotations")
                                        .get("title")
                                        .asString());
        assertTrue(byId.get("annotations")
                       .get("readOnlyHint")
                       .asBoolean());
        JsonNode open = tools.get(1);
        assertEquals("string", open.get("inputSchema")
                                   .get("properties")
                                   .get("customer")
                                   .get("type")
                                   .asString());
        assertNull(open.get("inputSchema")
                       .get("required"));
    }

    @Test
    void aToolOfARoleTheCallerLacksIsNotListed() throws Exception {
        JsonNode tools = result(modern("tools/list", "", null)).get("tools");

        assertEquals(List.of("Orders_open", "order_by_id"), names(tools));
    }

    @Test
    void aToolBehindAnAccessConstraintTheCallerDoesNotMeetIsNotListed() throws Exception {
        constrain("/shop/" + basePath() + "/open", "Manager");

        assertEquals(List.of("order_by_id"), names(result(modern("tools/list", "", null)).get("tools")));

        roles.add("Manager");
        assertEquals(List.of("Orders_open", "order_by_id"), names(result(modern("tools/list", "", null)).get("tools")));
    }

    @Test
    void aCallAnswersWhatTheOperationAnswers() throws Exception {
        JsonNode result =
                result(modern("tools/call", "\"name\":\"Orders_open\",\"arguments\":{\"customer\":\"Ада\",\"limit\":2},", "Orders_open"));

        assertFalse(result.get("isError")
                          .asBoolean());
        assertEquals("complete", result.get("resultType")
                                       .asString());
        JsonNode answered = JSON.readTree(result.get("content")
                                                .get(0)
                                                .get("text")
                                                .asString());
        assertEquals("Ада", answered.get("customer")
                                    .asString());
        assertEquals(2, answered.get("limit")
                                .asInt());
    }

    @Test
    void aPathParameterIsTakenFromTheArguments() throws Exception {
        JsonNode result = result(modern("tools/call", "\"name\":\"order_by_id\",\"arguments\":{\"id\":7},", "order_by_id"));

        assertFalse(result.get("isError")
                          .asBoolean());
        assertEquals(7, JSON.readTree(text(result))
                            .get("id")
                            .asInt());
    }

    @Test
    void aCallIsRefusedForAMissingRoleAsTheRestCallIs() throws Exception {
        JsonNode result = result(modern("tools/call", "\"name\":\"Orders_margins\",", "Orders_margins"));

        assertTrue(result.get("isError")
                         .asBoolean());
        assertEquals(403, JSON.readTree(text(result))
                              .get("status")
                              .asInt());

        roles.add("Accountant");
        assertFalse(result(modern("tools/call", "\"name\":\"Orders_margins\",", "Orders_margins")).get("isError")
                                                                                                  .asBoolean());
    }

    @Test
    void aCallIsRefusedByAnAccessConstraintOfTheProject() throws Exception {
        constrain("/shop/" + basePath() + "/7", "Manager");

        JsonNode refused = result(modern("tools/call", "\"name\":\"order_by_id\",\"arguments\":{\"id\":7},", "order_by_id"));
        assertTrue(refused.get("isError")
                          .asBoolean());
        assertTrue(text(refused).startsWith("Forbidden"), text(refused));

        JsonNode another = result(modern("tools/call", "\"name\":\"order_by_id\",\"arguments\":{\"id\":8},", "order_by_id"));
        assertFalse(another.get("isError")
                           .asBoolean());
    }

    @Test
    void anOperationThatWasNotOptedInIsNotCallable() throws Exception {
        JsonNode error = error(modern("tools/call", "\"name\":\"Orders_count\",", "Orders_count"));

        assertEquals(-32602, error.get("code")
                                  .asInt());
    }

    @Test
    void anArgumentCannotTurnTheCallIntoAnotherOperation() throws Exception {
        // "/count" is an operation of its own that was not opted in; it must not answer as order "count"
        JsonNode result = result(modern("tools/call", "\"name\":\"order_by_id\",\"arguments\":{\"id\":\"count\"},", "order_by_id"));

        assertTrue(result.get("isError")
                         .asBoolean());
        assertFalse(text(result).contains("41"), text(result));
    }

    @Test
    void aMissingPathParameterAndAnArgumentThatIsNoParameterAreToolErrors() throws Exception {
        assertTrue(result(modern("tools/call", "\"name\":\"order_by_id\",", "order_by_id")).get("isError")
                                                                                           .asBoolean());
        assertTrue(result(modern("tools/call", "\"name\":\"Orders_open\",\"arguments\":{\"customer\":{\"name\":\"x\"}},",
                "Orders_open")).get("isError")
                               .asBoolean());
    }

    @Test
    void anOperationRefusingAValueAnswersAToolError() throws Exception {
        JsonNode result = result(modern("tools/call", "\"name\":\"order_by_id\",\"arguments\":{\"id\":\"seven\"},", "order_by_id"));

        assertTrue(result.get("isError")
                         .asBoolean());
        assertEquals(400, JSON.readTree(text(result))
                              .get("status")
                              .asInt());
    }

    @Test
    void aStatelessRequestWhoseHeadersDisagreeWithItsBodyIsRefused() throws Exception {
        MockHttpServletResponse response = mvc.perform(caller(post(ENDPOINT)).header("MCP-Protocol-Version", "2026-07-28")
                                                                             .header("Mcp-Method", "tools/call")
                                                                             .header("Mcp-Name", "order_by_id")
                                                                             .content(
                                                                                     "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"Orders_open\","
                                                                                             + MODERN_META + "}}"))
                                              .andExpect(status().isBadRequest())
                                              .andReturn()
                                              .getResponse();

        assertEquals(-32020, JSON.readTree(response.getContentAsString())
                                 .get("error")
                                 .get("code")
                                 .asInt());
    }

    @Test
    void anUnknownRevisionIsRefusedWithTheOnesServed() throws Exception {
        String meta = MODERN_META.replace("2026-07-28", "2031-01-01");
        MockHttpServletResponse response = mvc.perform(caller(post(ENDPOINT)).header("MCP-Protocol-Version", "2031-01-01")
                                                                             .header("Mcp-Method", "tools/list")
                                                                             .content(
                                                                                     "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{"
                                                                                             + meta + "}}"))
                                              .andExpect(status().isBadRequest())
                                              .andReturn()
                                              .getResponse();

        JsonNode error = JSON.readTree(response.getContentAsString())
                             .get("error");
        assertEquals(-32022, error.get("code")
                                  .asInt());
        assertEquals("2031-01-01", error.get("data")
                                        .get("requested")
                                        .asString());
        assertEquals("2026-07-28", error.get("data")
                                        .get("supported")
                                        .get(0)
                                        .asString());
    }

    @Test
    void aClientOfAnEarlierRevisionIsServedWithoutASession() throws Exception {
        MockHttpServletResponse initialized = mvc.perform(caller(post(ENDPOINT)).content(
                "{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}"))
                                                 .andExpect(status().isOk())
                                                 .andReturn()
                                                 .getResponse();
        JsonNode handshake = JSON.readTree(initialized.getContentAsString())
                                 .get("result");
        assertEquals("2025-06-18", handshake.get("protocolVersion")
                                            .asString());
        assertTrue(handshake.get("capabilities")
                            .has("tools"));
        assertNull(initialized.getHeader("Mcp-Session-Id"));

        mvc.perform(caller(post(ENDPOINT)).header("MCP-Protocol-Version", "2025-06-18")
                                          .content("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))
           .andExpect(status().isAccepted());

        JsonNode listed = legacy("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
        assertEquals(List.of("Orders_open", "order_by_id"), names(listed.get("tools")));
        assertNull(listed.get("resultType"));

        JsonNode called = legacy(
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"order_by_id\",\"arguments\":{\"id\":\"9\"}}}");
        assertEquals(9, JSON.readTree(text(called))
                            .get("id")
                            .asInt());

        assertTrue(legacy("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ping\"}").isEmpty());
    }

    @Test
    void whatIsNoJsonRpcMessageIsRefused() throws Exception {
        mvc.perform(caller(post(ENDPOINT)).content("{not json"))
           .andExpect(status().isBadRequest());
        mvc.perform(caller(post(ENDPOINT)).content("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}]"))
           .andExpect(status().isBadRequest());
        assertEquals(-32601, error(modern("resources/list", "", null)).get("code")
                                                                      .asInt());
    }

    @Test
    void anApplicationWithoutToolsHasNoEndpointAndTheEndpointAnswersPostOnly() throws Exception {
        mvc.perform(caller(post("/services/mcp/warehouse")).content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
           .andExpect(status().isNotFound());
        mvc.perform(caller(get(ENDPOINT)))
           .andExpect(status().isMethodNotAllowed());
    }

    private MockHttpServletResponse modern(String method, String params, String name) throws Exception {
        MockHttpServletRequestBuilder request = caller(post(ENDPOINT)).header("MCP-Protocol-Version", "2026-07-28")
                                                                      .header("Mcp-Method", method)
                                                                      .content(("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method
                                                                              + "\",\"params\":{" + params + MODERN_META + "}}").getBytes(
                                                                                      StandardCharsets.UTF_8));
        if (name != null) {
            request.header("Mcp-Name", name);
        }
        return mvc.perform(request)
                  .andReturn()
                  .getResponse();
    }

    private JsonNode legacy(String message) throws Exception {
        MockHttpServletResponse response = mvc.perform(caller(post(ENDPOINT)).header("MCP-Protocol-Version", "2025-06-18")
                                                                             .content(message))
                                              .andExpect(status().isOk())
                                              .andReturn()
                                              .getResponse();
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                   .get("result");
    }

    private MockHttpServletRequestBuilder caller(MockHttpServletRequestBuilder request) {
        return request.with(servletRequest -> {
            servletRequest.setUserPrincipal(() -> "ada");
            servletRequest.setRemoteUser("ada");
            roles.forEach(servletRequest::addUserRole);
            return servletRequest;
        });
    }

    private void constrain(String path, String role) {
        Access access = new Access();
        access.setPath(path);
        access.setRole(role);
        when(accessVerifier.getMatchingSecurityAccesses(eq("HTTP"), eq(path), anyString())).thenReturn(List.of(access));
    }

    private static JsonNode result(MockHttpServletResponse response) throws Exception {
        assertEquals(200, response.getStatus(), response.getContentAsString(StandardCharsets.UTF_8));
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                   .get("result");
    }

    private static JsonNode error(MockHttpServletResponse response) throws Exception {
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                   .get("error");
    }

    private static String text(JsonNode result) {
        return result.get("content")
                     .get(0)
                     .get("text")
                     .asString();
    }

    private static List<String> names(JsonNode tools) {
        List<String> names = new ArrayList<>();
        tools.forEach(tool -> names.add(tool.get("name")
                                            .asString()));
        return names;
    }

    private static String basePath() {
        return Orders.class.getName()
                           .replace('.', '/');
    }

    /** The application's controller: three tools, an operation that was not opted in, and a write. */
    @Controller
    public static class Orders {

        @Get("/open")
        @Tool("Lists the orders of a customer that are not delivered yet.")
        public Map<String, Object> open(@QueryParam("customer") String customer, @QueryParam("limit") Integer limit) {
            return Map.of("customer", String.valueOf(customer), "limit", limit == null ? 10 : limit);
        }

        @Get("/{id}")
        @Tool(value = "Reads one order by its number.", name = "order_by_id")
        public Map<String, Object> byId(@PathParam("id") long id) {
            return Map.of("id", id);
        }

        @Get("/count")
        public Map<String, Object> count() {
            return Map.of("count", 41);
        }

        @Get("/margins")
        @Roles("Accountant")
        @Tool("Answers the margin of every open order.")
        public Map<String, Object> margins() {
            return Map.of("margin", 12);
        }

        @Delete("/cancel")
        @Tool("Cancels an order.")
        public void cancel() {
            throw new IllegalStateException("A write is never reached through a tool");
        }
    }

}
