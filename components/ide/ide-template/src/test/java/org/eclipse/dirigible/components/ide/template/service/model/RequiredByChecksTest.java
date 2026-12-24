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
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Which checks make a field required on the page, and the JavaScript they reach it as (dirigible
 * #9626).
 */
class RequiredByChecksTest {

    private static final String TYPE_IS_ONE = "(record.Type == null || record.Type === '' ? '1' : String(record.Type)) === '1'";

    private final Map<String, Object> type = property("Type", "DROPDOWN");
    private final Map<String, Object> unit = property("Unit", "DROPDOWN");

    @Test
    void anUngatedRequiredWhenAsksForTheFieldWhileItsConditionHolds() {
        process(requiredWhen(term("Type", true, "long", "1")));

        assertEquals("[{ when: record => " + TYPE_IS_ONE + ", tkey: 'checks.Product_requiredWhen_0', message: 'Goods\\' unit' }]",
                unit.get("requiredByChecksJs"));
        assertNull(type.get("requiredByChecksJs"));
    }

    @Test
    void aConditionMayAskWhetherAnotherValueIsSet() {
        process(requiredWhen(term("Note", false, "null", null)));

        assertEquals("[{ when: record => (record.Note == null || record.Note === '' ? '' : String(record.Note)) !== '', "
                + "tkey: 'checks.Product_requiredWhen_0', message: 'Goods\\' unit' }]", unit.get("requiredByChecksJs"));
    }

    @Test
    void aForbiddenEmptyValueIsAlwaysAskedFor() {
        process(forbidWhen(term("Unit", true, "null", null)));

        assertEquals("[{ when: record => true, tkey: 'checks.Product_forbidWhen_0', message: 'Goods\\' unit' }]",
                unit.get("requiredByChecksJs"));
    }

    @Test
    void anyOtherForbidWhenAsksForNothing() {
        assertUnmarked(forbidWhen(term("Unit", false, "null", null)));
        assertUnmarked(forbidWhen(term("Unit", true, "long", "1")));
        assertUnmarked(forbidWhen(term("Unit", true, "null", null), term("Type", true, "long", "1")));
        assertUnmarked(with(forbidWhen(term("Unit", true, "null", null)), "verbs", List.of("delete")));
    }

    @Test
    void aGatedCheckAWarningAndOneReadingAnotherRecordAskForNothing() {
        Map<String, Object> term = term("Type", true, "long", "1");
        assertUnmarked(with(requiredWhen(term), "status", "2"));
        assertUnmarked(with(requiredWhen(term), "severity", "warn"));
        assertUnmarked(with(requiredWhen(term), "pathLoads", List.of(new LinkedHashMap<>(
                Map.of("local", "hop0", "entity", "Customer", "perspective", "Customer", "sourceExpression", "entity.Customer")))));
        Map<String, Object> overTheLines = with(requiredWhen(), "whenAnyItem", List.of(term("VatRate", true, "decimal", "0")));
        assertUnmarked(with(overTheLines, "status", "2"));
    }

    @Test
    void aValueTheServerSuppliesIsMarkedAndLeftToTheServer() {
        type.put("followsKind", "lookup");
        process(requiredWhen(term("Type", true, "long", "1")));
        assertEquals("[{ when: record => " + TYPE_IS_ONE + " }]", unit.get("requiredByChecksJs"));

        type.remove("followsKind");
        unit.put("dataDefaultValue", "4");
        process(requiredWhen(term("Type", true, "long", "1")));
        assertEquals("[{ when: record => " + TYPE_IS_ONE + " }]", unit.get("requiredByChecksJs"));
    }

    @Test
    void aConditionOverAWithheldValueIsLeftToTheServer() {
        type.put("roleRead", "Accountant");
        assertUnmarked(requiredWhen(term("Type", true, "long", "1")));
    }

    @Test
    void aFieldAlreadyRequiredOrDerivedIsNotAskedForTwice() {
        for (String flag : List.of("isRequiredProperty", "isCalculatedProperty", "isReadOnlyProperty", "aggregate")) {
            unit.put(flag, "true");
            assertUnmarked(requiredWhen(term("Type", true, "long", "1")));
            unit.remove(flag);
        }
    }

    private void assertUnmarked(Map<String, Object> check) {
        process(check);
        assertNull(unit.get("requiredByChecksJs"), String.valueOf(check));
    }

    private void process(Map<String, Object> check) {
        unit.remove("requiredByChecksJs");
        type.put("dataDefaultValue", "1");
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("name", "Product");
        product.put("type", "PRIMARY");
        product.put("perspectiveName", "Products");
        product.put("properties", new ArrayList<>(List.of(type, unit, property("Note", "TEXTBOX"))));
        product.put("checks", new ArrayList<>(List.of(check)));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("entities", new ArrayList<>(List.of(product)));
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("genFolderName", "sales");
        ModelParameterProcessor.process(model, parameters);
    }

    @SafeVarargs
    private static Map<String, Object> requiredWhen(Map<String, Object>... when) {
        return check("requiredWhen", when);
    }

    @SafeVarargs
    private static Map<String, Object> forbidWhen(Map<String, Object>... when) {
        return check("forbidWhen", when);
    }

    @SafeVarargs
    private static Map<String, Object> check(String kind, Map<String, Object>... when) {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("kind", kind);
        check.put("field", "Unit");
        check.put("when", new ArrayList<>(List.of(when)));
        check.put("message", "Goods' unit");
        return check;
    }

    private static Map<String, Object> with(Map<String, Object> check, String key, Object value) {
        check.put(key, value);
        return check;
    }

    private static Map<String, Object> term(String property, boolean equal, String type, String value) {
        Map<String, Object> term = new LinkedHashMap<>();
        term.put("owner", "entity");
        term.put("property", property);
        term.put("equal", equal);
        term.put("type", type);
        if (value != null) {
            term.put("value", value);
        }
        term.put("numericKey", "long".equals(type));
        return term;
    }

    private static Map<String, Object> property(String name, String widgetType) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("name", name);
        property.put("dataType", "DROPDOWN".equals(widgetType) ? "INTEGER" : "VARCHAR");
        property.put("widgetType", widgetType);
        return property;
    }
}
