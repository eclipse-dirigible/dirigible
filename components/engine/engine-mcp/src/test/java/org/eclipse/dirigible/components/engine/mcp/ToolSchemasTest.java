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
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.components.security.filter.SecurityFilter;
import org.eclipse.dirigible.components.security.verifier.AccessVerifier;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.controller.ControllerClassConsumer;
import org.eclipse.dirigible.engine.java.controller.ControllerInvoker;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.controller.schema.OperationSchemas;
import org.eclipse.dirigible.engine.java.runtime.ClientBeansHolder;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.db.Column;
import org.eclipse.dirigible.sdk.db.Id;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.PathParam;
import org.eclipse.dirigible.sdk.http.QueryParam;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.eclipse.dirigible.sdk.platform.Documentation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The schemas a tool is listed with and the structured answer of a call (#9349), over the real
 * router and controller invoker: a typed result has an output schema - in the stateless revision
 * whatever its shape, in the earlier ones an object only - and its answer is also the structured
 * content; a result that says nothing about its shape has neither.
 */
class ToolSchemasTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String ENDPOINT = "/services/mcp/shop";

    private static final String MODERN_META =
            "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\",\"io.modelcontextprotocol/clientCapabilities\":{}}";

    private ControllerRouter router;

    private MockMvc mvc;

    @BeforeEach
    void publishTheShop() {
        router = new ControllerRouter();
        ComponentContainer container = new ComponentContainer(new ClientBeansHolder());
        LoadedClass orders = new LoadedClass("shop", Orders.class.getName(), Orders.class, Orders.class.getClassLoader());
        container.rebuild(List.of(orders));
        new ControllerClassConsumer(router, Optional.empty(), container).onClassLoaded(orders);

        StaticListableBeanFactory noBeans = new StaticListableBeanFactory();
        ControllerInvoker invoker =
                new ControllerInvoker(noBeans.getBeanProvider(ObjectMapper.class), noBeans.getBeanProvider(RefusalMessages.class));
        ToolCaller caller = new ToolCaller(router, invoker, new SecurityFilter(mock(AccessVerifier.class)));
        ToolCallGuard guard = PassingGuard.create();
        mvc = MockMvcBuilders.standaloneSetup(
                new McpEndpoint(new McpServer(new ToolCatalogue(router), caller, mock(ToolProposer.class), guard), guard))
                             .build();
    }

    @Test
    void aTypedResultIsListedWithTheSchemaOfItsOperation() throws Exception {
        JsonNode byId = tool(modernList(), "order_by_id");

        JsonNode output = byId.get("outputSchema");
        assertEquals(OperationSchemas.result(Orders.class.getMethod("byId", int.class))
                                     .orElseThrow(),
                output);
        assertEquals("object", output.get("type")
                                     .asString());
        assertEquals("Id", output.get("required")
                                 .get(0)
                                 .asString());
        assertEquals("What the order is for", output.at("/properties/Note/description")
                                                    .asString());
        assertEquals("The number of the order", byId.at("/inputSchema/properties/id/description")
                                                    .asString());

        // a list of records in the stateless revision
        assertEquals("array", tool(modernList(), "Orders_open").at("/outputSchema/type")
                                                               .asString());
        // a map that names no field type
        assertNull(tool(modernList(), "Orders_raw").get("outputSchema"));
    }

    @Test
    void aClientOfAnEarlierRevisionGetsAnOutputSchemaOfAnObjectOnly() throws Exception {
        JsonNode tools = legacy("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").get("tools");

        assertEquals("object", tool(tools, "order_by_id").at("/outputSchema/type")
                                                         .asString());
        assertNull(tool(tools, "Orders_open").get("outputSchema"));

        JsonNode called = legacy(
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"order_by_id\",\"arguments\":{\"id\":3}}}");
        assertEquals(JSON.readTree(text(called)), called.get("structuredContent"));
        JsonNode list =
                legacy("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"Orders_open\",\"arguments\":{}}}");
        assertNull(list.get("structuredContent"));
    }

    @Test
    void theAnswerOfATypedToolIsAlsoItsStructuredContent() throws Exception {
        JsonNode byId = call("order_by_id", "{\"id\":7}");
        assertFalse(byId.get("isError")
                        .asBoolean());
        assertEquals(JSON.readTree(text(byId)), byId.get("structuredContent"));
        assertEquals(7, byId.at("/structuredContent/Id")
                            .asInt());

        JsonNode open = call("Orders_open", "{}");
        assertTrue(open.get("structuredContent")
                       .isArray());

        assertNull(call("Orders_raw", "{}").get("structuredContent"));
        // an error is answered as text only
        JsonNode refused = call("order_by_id", "{\"id\":\"seven\"}");
        assertTrue(refused.get("isError")
                          .asBoolean());
        assertNull(refused.get("structuredContent"));
    }

    private JsonNode modernList() throws Exception {
        return modern("tools/list", "", null).get("tools");
    }

    private JsonNode call(String name, String arguments) throws Exception {
        return modern("tools/call", "\"name\":\"" + name + "\",\"arguments\":" + arguments + ",", name);
    }

    private JsonNode modern(String method, String params, String name) throws Exception {
        var request = post(ENDPOINT).with(this::signedIn)
                                    .header("MCP-Protocol-Version", "2026-07-28")
                                    .header("Mcp-Method", method)
                                    .content(("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":{" + params
                                            + MODERN_META + "}}").getBytes(StandardCharsets.UTF_8));
        if (name != null) {
            request.header("Mcp-Name", name);
        }
        return answer(mvc.perform(request)
                         .andReturn()
                         .getResponse()
                         .getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode legacy(String message) throws Exception {
        return answer(mvc.perform(post(ENDPOINT).with(this::signedIn)
                                                .header("MCP-Protocol-Version", "2025-06-18")
                                                .content(message))
                         .andReturn()
                         .getResponse()
                         .getContentAsString(StandardCharsets.UTF_8));
    }

    private org.springframework.mock.web.MockHttpServletRequest signedIn(org.springframework.mock.web.MockHttpServletRequest request) {
        request.setUserPrincipal(() -> "ada");
        request.setRemoteUser("ada");
        return request;
    }

    private static JsonNode answer(String body) {
        JsonNode result = JSON.readTree(body)
                              .get("result");
        assertTrue(result != null, body);
        return result;
    }

    private static JsonNode tool(JsonNode tools, String name) {
        for (JsonNode tool : tools) {
            if (name.equals(tool.get("name")
                                .asString())) {
                return tool;
            }
        }
        throw new AssertionError("No tool " + name + " in " + tools);
    }

    private static String text(JsonNode result) {
        return result.get("content")
                     .get(0)
                     .get("text")
                     .asString();
    }

    /** One tool answering a record, one a list of them, one a map that names no field type. */
    @Controller
    public static class Orders {

        @Get("/{id}")
        @Tool(value = "Reads one order by its number.", name = "order_by_id")
        public OrderEntity byId(@PathParam("id") @Documentation("The number of the order") int id) {
            OrderEntity order = new OrderEntity();
            order.Id = id;
            order.Note = "tea";
            return order;
        }

        @Get("/open")
        @Tool("Lists the orders that are not delivered yet.")
        public List<OrderEntity> open(@QueryParam("customer") String customer) {
            return Stream.of(byId(1), byId(2))
                         .filter(order -> customer == null || customer.equals(order.Note))
                         .toList();
        }

        @Get("/raw")
        @Tool("Answers whatever the shop keeps.")
        public Map<String, Object> raw() {
            return Map.of("anything", 1);
        }
    }

    public static class OrderEntity {

        @Id
        @Column(name = "ORDER_ID")
        public Integer Id;

        @Column(name = "ORDER_NOTE")
        @Documentation("What the order is for")
        public String Note;
    }

}
