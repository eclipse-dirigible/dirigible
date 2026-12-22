/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The texts an author writes for the reader - a field's help line, the application's title and
 * description - are catalog entries like every label (#9495), so a language catalog translates
 * them; the page reads them through {@code T()} from an attribute, so their default text arrives
 * escaped for one.
 */
class AuthoredTextsCatalogTest {

    @Test
    void aFieldsHelpLineAndTheApplicationsTitleAndDescriptionAreCatalogEntries() {
        Map<String, Object> catalog = new LinkedHashMap<>();

        ModelTranslations.fillEntityCatalog(model("Price < 100, \"net\" & rounded"), catalog);

        @SuppressWarnings("unchecked")
        Map<String, Object> texts = (Map<String, Object>) catalog.get("t");
        assertEquals("Price < 100, \"net\" & rounded", texts.get("ORDER_PRICE_description"));
        assertEquals("Order Desk", texts.get("appTitle"));
        assertEquals("Orders and their prices", texts.get("appDescription"));
    }

    @Test
    void aFieldWithoutAHelpLineAndAModelWithoutATitleAddNothing() {
        Map<String, Object> model = model(null);
        model.remove("title");
        model.remove("description");
        Map<String, Object> catalog = new LinkedHashMap<>();

        ModelTranslations.fillEntityCatalog(model, catalog);

        @SuppressWarnings("unchecked")
        Map<String, Object> texts = (Map<String, Object>) catalog.get("t");
        assertFalse(texts.containsKey("ORDER_PRICE_description"));
        assertFalse(texts.containsKey("appTitle"), "a project name is no text to translate");
        assertFalse(texts.containsKey("appDescription"));
    }

    @Test
    void theHelpLineReachesThePageEscapedForAnAttributesJavaScriptString() {
        Map<String, Object> model = model("Price < 100, \"net\" & rounded");
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("projectName", "shop");
        parameters.put("genFolderName", "shop");

        ModelParameterProcessor.process(model, parameters);

        @SuppressWarnings("unchecked")
        Map<String, Object> price = ((List<Map<String, Object>>) ((List<Map<String, Object>>) model.get("entities")).get(0)
                                                                                                                    .get("properties")).get(
                                                                                                                            0);
        assertEquals("Price \\u003c 100, \\u0022net\\u0022 \\u0026 rounded", price.get("descriptionJs"));
        Map<String, Object> plain = model(null);
        ModelParameterProcessor.process(plain, parameters);
        @SuppressWarnings("unchecked")
        Map<String, Object> bare = ((List<Map<String, Object>>) ((List<Map<String, Object>>) plain.get("entities")).get(0)
                                                                                                                   .get("properties")).get(
                                                                                                                           0);
        assertNull(bare.get("descriptionJs"));
    }

    private static Map<String, Object> model(String help) {
        Map<String, Object> price = new LinkedHashMap<>();
        price.put("name", "Price");
        price.put("dataName", "ORDER_PRICE");
        price.put("dataType", "DECIMAL");
        price.put("widgetType", "NUMBER");
        if (help != null) {
            price.put("description", help);
        }
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("name", "Order");
        order.put("dataName", "ORDER");
        order.put("type", "PRIMARY");
        order.put("perspectiveName", "Orders");
        order.put("properties", List.of(price));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("title", "Order Desk");
        model.put("description", "Orders and their prices");
        model.put("entities", List.of(order));
        return model;
    }
}
