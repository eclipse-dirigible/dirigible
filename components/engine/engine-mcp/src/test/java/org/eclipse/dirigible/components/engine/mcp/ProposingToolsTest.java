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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.controller.ControllerClassConsumer;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.runtime.ClientBeansHolder;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Delete;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.PathParam;
import org.eclipse.dirigible.sdk.http.Post;
import org.eclipse.dirigible.sdk.http.Put;
import org.eclipse.dirigible.sdk.http.QueryParam;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tools whose call becomes a proposal: which operations are ones, what their arguments are, and
 * what of a call reaches the operation when its person confirms.
 */
class ProposingToolsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ControllerRouter router = new ControllerRouter();

    private final ToolCatalogue catalogue = new ToolCatalogue(router);

    @BeforeEach
    void publish() {
        ComponentContainer container = new ComponentContainer(new ClientBeansHolder());
        LoadedClass loaded = new LoadedClass("shop", Orders.class.getName(), Orders.class, Orders.class.getClassLoader());
        container.rebuild(List.of(loaded));
        new ControllerClassConsumer(router, Optional.empty(), container).onClassLoaded(loaded);
    }

    @Test
    void theVerbDecidesWhetherAToolReadsOrProposes() {
        Map<String, Boolean> proposing = new java.util.LinkedHashMap<>();
        catalogue.of("shop")
                 .forEach(tool -> proposing.put(tool.name(), tool.proposes()));

        assertEquals(Map.of("open", true, "change", true, "read", false), proposing);
    }

    @Test
    void anOperationThatDeletesIsNeverATool() throws Exception {
        assertTrue(ToolDeclarations.refusalOf(Orders.class.getMethod("remove", Integer.class))
                                   .orElseThrow()
                                   .contains("@Post or @Put"));
    }

    @Test
    void aProposingToolTakesNoQueryParameters() throws Exception {
        // everything a proposal would write is a field its person reviews, never a parameter beside them
        assertTrue(ToolDeclarations.refusalOf(Orders.class.getMethod("flagged", String.class, Order.class))
                                   .orElseThrow()
                                   .contains("@QueryParam"));
    }

    @Test
    void theArgumentsAreThePathAndTheFieldsOfTheBodyAndNothingElse() {
        ObjectNode schema = ToolSchemas.inputOf(tool("change").route());

        assertEquals(List.of("id", "Note", "Priority"), schema.get("properties")
                                                              .propertyNames()
                                                              .stream()
                                                              .toList());
        // the record's key is needed; a field that may be empty may be left out
        assertEquals(List.of("id"), schema.get("required")
                                          .valueStream()
                                          .map(JsonNode::asString)
                                          .toList());
        assertFalse(schema.get("additionalProperties")
                          .asBoolean());
    }

    @Test
    void anArgumentTheToolDoesNotDeclareIsRefused() {
        ObjectNode schema = ToolSchemas.inputOf(tool("change").route());

        assertEquals(Optional.empty(), ProposalArguments.refusalOf(schema, json("{\"id\":7,\"Note\":\"n\",\"Priority\":null}")));
        assertTrue(ProposalArguments.refusalOf(schema, json("{\"id\":7,\"Status\":2}"))
                                    .orElseThrow()
                                    .contains("[Status] is not an argument of this tool"));
        assertTrue(ProposalArguments.refusalOf(schema, json("{\"Note\":\"n\"}"))
                                    .orElseThrow()
                                    .contains("[id] is required"));
        assertTrue(ProposalArguments.refusalOf(schema, json("{\"id\":7,\"Priority\":\"high\"}"))
                                    .orElseThrow()
                                    .contains("[Priority] is not a value the tool takes"));
        assertTrue(ProposalArguments.refusalOf(schema, json("{\"id\":7,\"Note\":{\"nested\":true}}"))
                                    .orElseThrow()
                                    .contains("[Note] is not a value the tool takes"));
    }

    @Test
    void theOperationReceivesTheFieldsThatCarryAValueAndThePathItsKey() {
        ToolDefinition change = tool("change");
        JsonNode arguments = json("{\"id\":7,\"Note\":\"call back\",\"Priority\":null}");

        assertEquals(Map.of("id", "7"), ProposalArguments.pathValues(change.route(), arguments));
        // the key is the address, and a field given as null proposes nothing
        assertEquals(json("{\"Note\":\"call back\"}"), ProposalArguments.body(change.route(), arguments));
    }

    private ToolDefinition tool(String name) {
        return catalogue.of("shop")
                        .stream()
                        .filter(tool -> tool.name()
                                            .equals(name))
                        .findFirst()
                        .orElseThrow();
    }

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    public record Order(String Note, Integer Priority) {
    }

    @Controller
    public static class Orders {

        @Get("/read/{id}")
        @Tool(value = "Reads an order.", name = "read")
        public String read(@PathParam("id") Integer id) {
            return "read " + id;
        }

        @Post("/open")
        @Tool(value = "Opens an order.", name = "open")
        public String open(@Body Order order) {
            return "opened " + order;
        }

        @Put("/change/{id}")
        @Tool(value = "Changes an order.", name = "change")
        public String change(@PathParam("id") Integer id, @Body Order order) {
            return "changed " + id + " " + order;
        }

        @Delete("/remove/{id}")
        @Tool("Removes an order.")
        public String remove(@PathParam("id") Integer id) {
            return "removed " + id;
        }

        @Post("/flagged")
        @Tool("Opens an order with a flag beside its fields.")
        public String flagged(@QueryParam("flag") String flag, @Body Order order) {
            return "flagged " + flag + " " + order;
        }
    }
}
