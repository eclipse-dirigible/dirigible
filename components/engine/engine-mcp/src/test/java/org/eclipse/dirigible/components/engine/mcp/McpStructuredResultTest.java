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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A tool that lists an output schema answers a value of it, or a tool error: never a success
 * without one (#9349).
 */
class McpStructuredResultTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String ENDPOINT = "/services/mcp/shop";

    private MockMvc mvc;

    @BeforeEach
    void publishTheShop() {
        ControllerRouter router = new ControllerRouter();
        ComponentContainer container = new ComponentContainer(new ClientBeansHolder());
        LoadedClass receipts = new LoadedClass("shop", Receipts.class.getName(), Receipts.class, Receipts.class.getClassLoader());
        container.rebuild(List.of(receipts));
        new ControllerClassConsumer(router, Optional.empty(), container).onClassLoaded(receipts);

        StaticListableBeanFactory noBeans = new StaticListableBeanFactory();
        ControllerInvoker invoker =
                new ControllerInvoker(noBeans.getBeanProvider(ObjectMapper.class), noBeans.getBeanProvider(RefusalMessages.class));
        ToolCaller caller = new ToolCaller(router, invoker, new SecurityFilter(mock(AccessVerifier.class)));
        mvc = MockMvcBuilders.standaloneSetup(new McpEndpoint(new McpServer(new ToolCatalogue(router), caller)))
                             .build();
    }

    @Test
    void aTypedAnswerIsTheStructuredContentOfTheCall() throws Exception {
        for (String revision : List.of("2026-07-28", "2025-06-18")) {
            JsonNode result = call(revision, 7);

            assertFalse(result.get("isError")
                              .asBoolean(),
                    revision);
            JsonNode structured = result.get("structuredContent");
            assertEquals(JSON.readTree(text(result)), structured, revision);
            assertEquals("Ада", structured.get("customer")
                                          .asString(),
                    revision);
        }
    }

    @Test
    void noAnswerFromATypedToolIsAToolError() throws Exception {
        for (String revision : List.of("2026-07-28", "2025-06-18")) {
            JsonNode result = call(revision, 0);

            assertTrue(result.get("isError")
                             .asBoolean(),
                    revision);
            assertNull(result.get("structuredContent"), revision);
            assertEquals("The operation answered no value of the tool's output schema.", text(result), revision);
        }
    }

    private JsonNode call(String revision, long id) throws Exception {
        String meta = revision.equals("2026-07-28")
                ? ",\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\",\"io.modelcontextprotocol/clientCapabilities\":{}}"
                : "";
        var request = post(ENDPOINT).header("MCP-Protocol-Version", revision)
                                    .content(("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"receipt\","
                                            + "\"arguments\":{\"id\":" + id + "}" + meta + "}}").getBytes(StandardCharsets.UTF_8))
                                    .with(servletRequest -> {
                                        servletRequest.setUserPrincipal(() -> "ada");
                                        servletRequest.setRemoteUser("ada");
                                        return servletRequest;
                                    });
        if (revision.equals("2026-07-28")) {
            request.header("Mcp-Method", "tools/call")
                   .header("Mcp-Name", "receipt");
        }
        MockHttpServletResponse response = mvc.perform(request)
                                              .andReturn()
                                              .getResponse();
        assertEquals(200, response.getStatus(), response.getContentAsString(StandardCharsets.UTF_8));
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                   .get("result");
    }

    private static String text(JsonNode result) {
        return result.get("content")
                     .get(0)
                     .get("text")
                     .asString();
    }

    /** A receipt as the tool answers it. */
    public record Receipt(long id, String customer) {
    }

    /** One typed tool, which answers {@code null} for the receipt that does not exist. */
    @Controller
    public static class Receipts {

        @Get("/{id}")
        @Tool(value = "Reads one receipt by its number.", name = "receipt")
        public Receipt byId(@PathParam("id") long id) {
            return id == 0 ? null : new Receipt(id, "Ада");
        }
    }

}
