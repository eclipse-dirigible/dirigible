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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.components.security.filter.SecurityFilter;
import org.eclipse.dirigible.components.security.verifier.AccessVerifier;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.controller.ControllerClassConsumer;
import org.eclipse.dirigible.engine.java.controller.ControllerInvoker;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.runtime.ClientBeansHolder;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.PathParam;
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
 * The endpoint of the group of every application, over the real router, invoker and access
 * decision: two applications that both offer a tool named {@code lookup}, one of them only to a
 * role of its own.
 */
class McpGroupEndpointTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String GROUP = "/services/mcp";

    private static final String MODERN_META =
            "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\",\"io.modelcontextprotocol/clientCapabilities\":{}}";

    private final List<String> roles = new ArrayList<>();

    private final ControllerRouter router = new ControllerRouter();

    private final LoadedClass orders = loaded("shop", Orders.class);

    private final LoadedClass stock = loaded("warehouse", Stock.class);

    private MockMvc mvc;

    @BeforeEach
    void publishBothApplications() {
        install(orders);
        install(stock);

        StaticListableBeanFactory noBeans = new StaticListableBeanFactory();
        ControllerInvoker invoker =
                new ControllerInvoker(noBeans.getBeanProvider(ObjectMapper.class), noBeans.getBeanProvider(RefusalMessages.class));
        ToolCallGuard guard = PassingGuard.create();
        ToolCaller caller = new ToolCaller(router, invoker, new SecurityFilter(mock(AccessVerifier.class)));
        mvc = MockMvcBuilders.standaloneSetup(
                new McpEndpoint(new McpServer(new ToolCatalogue(router), caller, mock(ToolProposer.class), guard), guard))
                             .build();
    }

    @Test
    void oneConnectionListsTheToolsOfEveryApplicationEachNamedAfterIt() throws Exception {
        roles.add("Accountant");
        roles.add("Storekeeper");

        assertEquals(List.of("shop__Orders_margins", "shop__lookup", "warehouse__Stock_levels", "warehouse__lookup"),
                names(result(GROUP, "tools/list", "", null).get("tools")));
    }

    @Test
    void twoToolsOfTheSameNameAreEachCalledInTheirOwnApplication() throws Exception {
        roles.add("Storekeeper");

        JsonNode shop = result(GROUP, "tools/call", "\"name\":\"shop__lookup\",\"arguments\":{\"id\":7},", "shop__lookup");
        JsonNode warehouse = result(GROUP, "tools/call", "\"name\":\"warehouse__lookup\",\"arguments\":{\"id\":7},", "warehouse__lookup");

        assertFalse(shop.get("isError")
                        .asBoolean());
        assertEquals("shop", JSON.readTree(text(shop))
                                 .get("application")
                                 .asString());
        assertFalse(warehouse.get("isError")
                             .asBoolean());
        assertEquals("warehouse", JSON.readTree(text(warehouse))
                                      .get("application")
                                      .asString());
    }

    @Test
    void aCallerWithoutARoleInOneApplicationSeesNoneOfItsToolsAndKeepsTheRest() throws Exception {
        roles.add("Accountant");

        assertEquals(List.of("shop__Orders_margins", "shop__lookup"), names(result(GROUP, "tools/list", "", null).get("tools")));

        // a call made with a name the list did not give is refused by the operation's roles, as on REST
        JsonNode refused = result(GROUP, "tools/call", "\"name\":\"warehouse__lookup\",\"arguments\":{\"id\":7},", "warehouse__lookup");
        assertTrue(refused.get("isError")
                          .asBoolean());
        assertEquals(403, JSON.readTree(text(refused))
                              .get("status")
                              .asInt());
    }

    @Test
    void installingOrRemovingAnApplicationChangesTheListOfTheSameEndpoint() throws Exception {
        roles.add("Storekeeper");
        assertEquals(List.of("shop__lookup", "warehouse__Stock_levels", "warehouse__lookup"),
                names(result(GROUP, "tools/list", "", null).get("tools")));

        uninstall(stock);
        assertEquals(List.of("shop__lookup"), names(result(GROUP, "tools/list", "", null).get("tools")));
        assertEquals(-32602,
                error(GROUP, "tools/call", "\"name\":\"warehouse__lookup\",\"arguments\":{\"id\":7},", "warehouse__lookup").get("code")
                                                                                                                           .asInt());

        install(stock);
        assertEquals(List.of("shop__lookup", "warehouse__Stock_levels", "warehouse__lookup"),
                names(result(GROUP, "tools/list", "", null).get("tools")));
    }

    @Test
    void theGroupIsServedWhileNoApplicationOffersATool() throws Exception {
        uninstall(orders);
        uninstall(stock);

        assertTrue(result(GROUP, "tools/list", "", null).get("tools")
                                                        .isEmpty());
        assertEquals("localhost", result(GROUP, "server/discover", "", null).get("_meta")
                                                                            .get("io.modelcontextprotocol/serverInfo")
                                                                            .get("name")
                                                                            .asString());
    }

    @Test
    void theGroupKnowsAToolByItsNameInTheGroupOnlyAndTheApplicationsKeepTheirOwnNames() throws Exception {
        assertEquals(-32602, error(GROUP, "tools/call", "\"name\":\"lookup\",\"arguments\":{\"id\":7},", "lookup").get("code")
                                                                                                                  .asInt());

        assertEquals(List.of("lookup"), names(result(GROUP + "/shop", "tools/list", "", null).get("tools")));
        JsonNode own = result(GROUP + "/shop", "tools/call", "\"name\":\"lookup\",\"arguments\":{\"id\":7},", "lookup");
        assertEquals("shop", JSON.readTree(text(own))
                                 .get("application")
                                 .asString());
    }

    @Test
    void aClientOfAnEarlierRevisionIsServedByTheGroupToo() throws Exception {
        roles.add("Storekeeper");
        MockHttpServletResponse response = mvc.perform(caller(post(GROUP)).header("MCP-Protocol-Version", "2025-06-18")
                                                                          .content(
                                                                                  "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"warehouse__lookup\",\"arguments\":{\"id\":3}}}"))
                                              .andReturn()
                                              .getResponse();

        JsonNode result = JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                              .get("result");
        assertEquals(3, JSON.readTree(text(result))
                            .get("id")
                            .asInt());
    }

    private void install(LoadedClass application) {
        ComponentContainer container = new ComponentContainer(new ClientBeansHolder());
        container.rebuild(List.of(application));
        new ControllerClassConsumer(router, Optional.empty(), container).onClassLoaded(application);
    }

    private void uninstall(LoadedClass application) {
        new ControllerClassConsumer(router, Optional.empty(), new ComponentContainer(new ClientBeansHolder())).onClassUnloaded(application);
    }

    private static LoadedClass loaded(String project, Class<?> controller) {
        return new LoadedClass(project, controller.getName(), controller, controller.getClassLoader());
    }

    private MockHttpServletResponse modern(String endpoint, String method, String params, String name) throws Exception {
        MockHttpServletRequestBuilder request = caller(post(endpoint)).header("MCP-Protocol-Version", "2026-07-28")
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

    private JsonNode result(String endpoint, String method, String params, String name) throws Exception {
        MockHttpServletResponse response = modern(endpoint, method, params, name);
        assertEquals(200, response.getStatus(), response.getContentAsString(StandardCharsets.UTF_8));
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                   .get("result");
    }

    private JsonNode error(String endpoint, String method, String params, String name) throws Exception {
        return JSON.readTree(modern(endpoint, method, params, name).getContentAsString(StandardCharsets.UTF_8))
                   .get("error");
    }

    private MockHttpServletRequestBuilder caller(MockHttpServletRequestBuilder request) {
        return request.with(servletRequest -> {
            servletRequest.setUserPrincipal(() -> "ada");
            servletRequest.setRemoteUser("ada");
            roles.forEach(servletRequest::addUserRole);
            return servletRequest;
        });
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

    /** The shop's controller: a tool every user may call and one of a role of its own. */
    @Controller
    public static class Orders {

        @Get("/{id}")
        @Tool(value = "Reads one order by its number.", name = "lookup")
        public Map<String, Object> byId(@PathParam("id") long id) {
            return Map.of("application", "shop", "id", id);
        }

        @Get("/margins")
        @Roles("Accountant")
        @Tool("Answers the margin of every open order.")
        public Map<String, Object> margins() {
            return Map.of("margin", 12);
        }
    }

    /** The warehouse's controller: a tool named as the shop's, and every tool behind its own role. */
    @Controller
    public static class Stock {

        @Get("/{id}")
        @Roles("Storekeeper")
        @Tool(value = "Reads the stock of one article by its number.", name = "lookup")
        public Map<String, Object> byId(@PathParam("id") long id) {
            return Map.of("application", "warehouse", "id", id);
        }

        @Get("/levels")
        @Roles("Storekeeper")
        @Tool("Lists the articles below their reorder level.")
        public Map<String, Object> levels() {
            return Map.of("below", 2);
        }
    }

}
