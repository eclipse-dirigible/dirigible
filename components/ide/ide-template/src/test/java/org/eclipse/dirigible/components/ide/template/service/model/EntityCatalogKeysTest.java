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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The en-US catalog of an entity model carries only the texts a generated page reads (#9496): the
 * perspectives' and navigations' labels and headers were a leftover of the retired AngularJS stack,
 * which every translator translated for nothing.
 */
class EntityCatalogKeysTest {

    @Test
    void perspectivesAndNavigationsAddNoKeys() {
        Map<String, Object> catalog = new LinkedHashMap<>();

        ModelTranslations.fillEntityCatalog(model(), catalog);

        @SuppressWarnings("unchecked")
        Map<String, Object> texts = (Map<String, Object>) catalog.get("t");
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("PURCHASE_ORDER", "Purchase Order");
        expected.put("PURCHASE_ORDER_plural", "Purchase Orders");
        expected.put("PURCHASE_ORDER_NUMBER", "Number");
        assertEquals(expected, texts);
    }

    private static Map<String, Object> model() {
        Map<String, Object> number = new LinkedHashMap<>();
        number.put("name", "Number");
        number.put("dataName", "PURCHASE_ORDER_NUMBER");
        number.put("dataType", "VARCHAR");
        number.put("widgetType", "TEXTBOX");
        number.put("perspectiveName", "PurchaseOrder");
        number.put("perspectiveHeader", "Purchasing");
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("name", "PurchaseOrder");
        entity.put("dataName", "PURCHASE_ORDER");
        entity.put("type", "PRIMARY");
        entity.put("perspectiveName", "PurchaseOrder");
        entity.put("properties", List.of(number));
        Map<String, Object> perspective = new LinkedHashMap<>();
        perspective.put("name", "PurchaseOrder");
        perspective.put("label", "Purchase Orders");
        perspective.put("header", "Purchasing");
        Map<String, Object> navigation = new LinkedHashMap<>();
        navigation.put("id", "purchasing");
        navigation.put("label", "Purchasing");
        navigation.put("header", "Procurement");
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("entities", List.of(entity));
        model.put("perspectives", List.of(perspective));
        model.put("navigations", List.of(navigation));
        return model;
    }
}
