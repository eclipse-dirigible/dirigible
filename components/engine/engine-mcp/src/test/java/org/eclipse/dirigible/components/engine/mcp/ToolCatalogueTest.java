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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.controller.ControllerClassConsumer;
import org.eclipse.dirigible.engine.java.controller.ControllerRouter;
import org.eclipse.dirigible.engine.java.runtime.ClientBeansHolder;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.Delete;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.junit.jupiter.api.Test;

class ToolCatalogueTest {

    private final ControllerRouter router = new ControllerRouter();

    private final ToolCatalogue catalogue = new ToolCatalogue(router);

    @Test
    void onlyAReadWithADescriptionAndAUsableNameIsOffered() throws Exception {
        publish("shop", Declarations.class);

        assertEquals(List.of("Declarations_read"), catalogue.of("shop")
                                                            .stream()
                                                            .map(ToolDefinition::name)
                                                            .toList());
        assertTrue(ToolDeclarations.refusalOf(Declarations.class.getMethod("write"))
                                   .orElseThrow()
                                   .contains("@Get"));
        assertTrue(ToolDeclarations.refusalOf(Declarations.class.getMethod("filtered", String.class))
                                   .orElseThrow()
                                   .contains("@Body"));
        assertTrue(ToolDeclarations.refusalOf(Declarations.class.getMethod("undescribed"))
                                   .orElseThrow()
                                   .contains("description"));
        assertTrue(ToolDeclarations.refusalOf(Declarations.class.getMethod("misnamed"))
                                   .orElseThrow()
                                   .contains("orders.list"));
    }

    @Test
    void aNameDeclaredTwiceIsOfferedByNeitherDeclaration() {
        publish("shop", Twice.class);

        assertEquals(List.of("third"), catalogue.of("shop")
                                                .stream()
                                                .map(ToolDefinition::name)
                                                .toList());
        assertEquals(Set.of("same"), catalogue.duplicateNames("shop"));
    }

    @Test
    void aProjectSeesItsOwnToolsOnly() {
        publish("shop", Twice.class);

        assertTrue(catalogue.of("warehouse")
                            .isEmpty());
    }

    @Test
    void theGroupOffersEveryProjectsToolsEachNamedAfterItsProject() {
        publish("shop", Twice.class);
        publish("warehouse", Declarations.class);

        // the name "same", declared twice in the shop, stays out of the group as out of the shop
        assertEquals(List.of("shop__third", "warehouse__Declarations_read"), catalogue.ofGroup()
                                                                                      .stream()
                                                                                      .map(ToolDefinition::name)
                                                                                      .toList());
        assertEquals("warehouse", catalogue.ofGroup()
                                           .get(1)
                                           .entry()
                                           .project());
    }

    @Test
    void aProjectNameIsMadeFitForAToolName() {
        assertEquals("my_shop_v2__orders", ToolDeclarations.groupNameOf("my.shop v2", "orders"));
        assertEquals("sales-eu__Orders_open", ToolDeclarations.groupNameOf("sales-eu", "Orders_open"));
    }

    @Test
    void aNameLongerThanAToolNameIsShortenedWithADigestOfTheWholeName() {
        String project = "a".repeat(40);
        String shortened = ToolDeclarations.groupNameOf(project, "b".repeat(30));

        assertEquals(64, shortened.length());
        assertTrue(shortened.matches("a{40}__b{13}_[0-9a-f]{8}"), shortened);
        assertEquals(shortened, ToolDeclarations.groupNameOf(project, "b".repeat(30)));
        // the same first 55 characters, another tool: another name
        assertNotEquals(shortened, ToolDeclarations.groupNameOf(project, "b".repeat(29) + "c"));
        assertEquals(project + "__" + "b".repeat(22), ToolDeclarations.groupNameOf(project, "b".repeat(22)));
    }

    @Test
    void aNameInTheGroupThatTwoToolsWouldCarryIsOfferedByNeither() {
        publish("my.shop", Twice.class);
        publish("my_shop", Twice.class);
        publish("warehouse", Declarations.class);

        assertEquals(List.of("warehouse__Declarations_read"), catalogue.ofGroup()
                                                                       .stream()
                                                                       .map(ToolDefinition::name)
                                                                       .toList());
        assertEquals(List.of("my.shop", "my_shop"), catalogue.duplicateGroupNames()
                                                             .get("my_shop__third")
                                                             .stream()
                                                             .map(tool -> tool.entry()
                                                                              .project())
                                                             .toList());
    }

    @Test
    void aToolIsTitledAsDeclaredAndByItsNameOtherwise() {
        publish("shop", Titled.class);

        assertEquals(List.of("Titled find customers", "Read HTTP logs", "Поръчки за деня", "___", "Orders by city 2"),
                List.of("Titled_findCustomers", "readHTTPLogs", "todays_orders", "___", "orders-by_city_2")
                    .stream()
                    .map(this::titleInTheShop)
                    .toList());
    }

    @Test
    void theGroupsTitlesNameTheProject() {
        publish("my.shop", Titled.class);
        publish("warehouse", Titled.class);

        assertEquals(List.of("Поръчки за деня (my.shop)", "Поръчки за деня (warehouse)"), catalogue.ofGroup()
                                                                                                   .stream()
                                                                                                   .filter(tool -> tool.name()
                                                                                                                       .endsWith(
                                                                                                                               "__todays_orders"))
                                                                                                   .map(ToolDefinition::title)
                                                                                                   .toList());
    }

    private String titleInTheShop(String name) {
        return catalogue.of("shop")
                        .stream()
                        .filter(tool -> name.equals(tool.name()))
                        .findFirst()
                        .orElseThrow()
                        .title();
    }

    private void publish(String project, Class<?> controller) {
        ComponentContainer container = new ComponentContainer(new ClientBeansHolder());
        LoadedClass loaded = new LoadedClass(project, controller.getName(), controller, controller.getClassLoader());
        container.rebuild(List.of(loaded));
        new ControllerClassConsumer(router, Optional.empty(), container).onClassLoaded(loaded);
    }

    @Controller
    public static class Declarations {

        @Get("/read")
        @Tool("Reads.")
        public String read() {
            return "read";
        }

        @Delete("/write")
        @Tool("Deletes.")
        public void write() {}

        @Get("/filtered")
        @Tool("Reads by a filter sent as a body.")
        public String filtered(@Body String filter) {
            return filter;
        }

        @Get("/undescribed")
        @Tool(" ")
        public String undescribed() {
            return "";
        }

        @Get("/misnamed")
        @Tool(value = "Lists the orders.", name = "orders.list")
        public String misnamed() {
            return "";
        }
    }

    @Controller
    public static class Titled {

        @Get("/customers")
        @Tool("Finds the customers.")
        public String findCustomers() {
            return "";
        }

        @Get("/logs")
        @Tool(value = "Reads the logs.", name = "readHTTPLogs", title = " ")
        public String logs() {
            return "";
        }

        @Get("/orders")
        @Tool(value = "Lists the orders of today.", name = "todays_orders", title = " Поръчки за деня ")
        public String orders() {
            return "";
        }

        @Get("/nameless")
        @Tool(value = "Reads.", name = "___")
        public String nameless() {
            return "";
        }

        @Get("/cities")
        @Tool(value = "Counts the orders of each city.", name = "orders-by_city_2")
        public String cities() {
            return "";
        }
    }

    @Controller
    public static class Twice {

        @Get("/first")
        @Tool(value = "The first.", name = "same")
        public String first() {
            return "first";
        }

        @Get("/second")
        @Tool(value = "The second.", name = "same")
        public String second() {
            return "second";
        }

        @Get("/third")
        @Tool(value = "The third.", name = "third")
        public String third() {
            return "third";
        }
    }

}
