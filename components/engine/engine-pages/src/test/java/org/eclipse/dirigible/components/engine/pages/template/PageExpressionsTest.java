/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.expression.spel.SpelEvaluationException;

import tools.jackson.databind.ObjectMapper;

class PageExpressionsTest {

    /** Data read through public fields, as a generated entity is. */
    public static final class Entity {

        public String Name = "Shirt";

        public String Missing;
    }

    /** Data read through getters. */
    public static final class Bean {

        public String getTitle() {
            return "Hat";
        }

        public boolean isActive() {
            return true;
        }

        public static String secret() {
            return "static";
        }
    }

    /**
     * Data read through record accessors.
     *
     * @param sku the stock keeping unit
     * @param price the price
     */
    public record Item(String sku, int price) {
    }

    private final PageExpressions expressions = new PageExpressions(new PageFunctions(new ObjectMapper()));

    private Object evaluate(String source, Map<String, Object> model) {
        return expressions.evaluate(expressions.parse(source), Scope.root(TestTemplates.context(), model));
    }

    private Object evaluate(String source, String name, Object value) {
        Map<String, Object> model = new HashMap<>();
        model.put(name, value);
        return evaluate(source, model);
    }

    @Test
    void aBareNameReadsTheInnermostFrameThatDeclaresIt() {
        Scope root = Scope.root(TestTemplates.context(), Map.of("name", "outer", "shop", "Demo"));
        Scope inner = root.with(Map.of("name", "inner"));

        assertEquals("inner", expressions.evaluate(expressions.parse("name"), inner));
        assertEquals("Demo", expressions.evaluate(expressions.parse("shop"), inner));
        assertEquals("outer", expressions.evaluate(expressions.parse("name"), root));
    }

    @Test
    void theSameParsedExpressionFailsWhereItsNameIsNotDeclared() {
        var expression = expressions.parse("item");
        Scope root = Scope.root(TestTemplates.context(), Map.of());

        assertEquals("a", expressions.evaluate(expression, root.with(Map.of("item", "a"))));
        assertThrows(SpelEvaluationException.class, () -> expressions.evaluate(expression, root));
        assertEquals("b", expressions.evaluate(expression, root.with(Map.of("item", "b"))));
    }

    @Test
    void anUnknownNameIsAnErrorNotAnEmptyText() {
        SpelEvaluationException failed = assertThrows(SpelEvaluationException.class, () -> evaluate("prodcut", Map.of("product", "x")));

        assertTrue(failed.getMessage()
                         .contains("prodcut"),
                failed.getMessage());
    }

    @Test
    void aNameDeclaredWithNothingReadsAsNothing() {
        assertNull(evaluate("badge", "badge", null));
    }

    @Test
    void dataIsReadThroughPublicFieldsGettersRecordAccessorsAndMapKeys() {
        assertEquals("Shirt", evaluate("product.Name", "product", new Entity()));
        assertEquals("Hat", evaluate("product.title", "product", new Bean()));
        assertEquals(true, evaluate("product.active", "product", new Bean()));
        assertEquals("A-1", evaluate("product.sku", "product", new Item("A-1", 5)));
        assertEquals(5, evaluate("product.price", "product", new Item("A-1", 5)));
        assertEquals("Demo", evaluate("shop.name", "shop", Map.of("name", "Demo")));
    }

    @Test
    void aKeyAMapDoesNotHoldIsAnErrorByDotAndNothingByIndex() {
        Map<String, Object> shop = Map.of("name", "Demo");

        assertThrows(SpelEvaluationException.class, () -> evaluate("shop.owner", "shop", shop));
        assertNull(evaluate("shop['owner']", "shop", shop));
    }

    @Test
    void theSameExpressionReadsAMapAndThenAnObject() {
        var expression = expressions.parse("product.Name");
        Scope root = Scope.root(TestTemplates.context(), Map.of());

        assertEquals("Map", expressions.evaluate(expression, root.with(Map.of("product", Map.of("Name", "Map")))));
        assertEquals("Shirt", expressions.evaluate(expression, root.with(Map.of("product", new Entity()))));
        assertThrows(SpelEvaluationException.class,
                () -> expressions.evaluate(expression, root.with(Map.of("product", Map.of("other", 1)))));
    }

    @Test
    void readingThroughNothingFailsUnlessWrittenAsOptional() {
        assertThrows(SpelEvaluationException.class, () -> evaluate("product.Missing.length()", "product", new Entity()));
        assertNull(evaluate("product.Missing?.length()", "product", new Entity()));
        assertEquals("none", evaluate("product.Missing ?: 'none'", "product", new Entity()));
    }

    @Test
    void theMethodsOfTheDataCanBeCalledButNotItsClassOrAStaticOne() {
        assertEquals("SHIRT", evaluate("product.Name.toUpperCase()", "product", new Entity()));
        assertEquals(2, evaluate("products.size()", "products", List.of(1, 2)));
        assertThrows(SpelEvaluationException.class, () -> evaluate("product.getClass()", "product", new Entity()));
        assertThrows(SpelEvaluationException.class, () -> evaluate("product.secret()", "product", new Bean()));
    }

    @Test
    void aHelperIsABareCallAndAnythingElseCalledBareIsAnError() {
        assertEquals("/site/products", evaluate("url('/products')", Map.of()));
        assertThrows(SpelEvaluationException.class, () -> evaluate("urll('/products')", Map.of()));
        assertThrows(SpelEvaluationException.class, () -> evaluate("toString()", Map.of()));
    }

    @Test
    void whereTheLanguageNeedsABooleanItReadsWhatIsThereAsTrue() {
        Map<String, Object> model = new HashMap<>();
        model.put("name", "Shirt");
        model.put("empty", "");
        model.put("tags", List.of());
        model.put("nothing", null);
        model.put("count", 3);

        assertEquals(true, evaluate("not empty", model));
        assertEquals(true, evaluate("!nothing", model));
        assertEquals(false, evaluate("name and tags", model));
        assertEquals(true, evaluate("nothing or count", model));
        assertEquals("yes", evaluate("name ? 'yes' : 'no'", model));
        assertEquals("no", evaluate("tags ? 'yes' : 'no'", model));
    }

    @Test
    void comparisonsReadWithoutTheCharactersMarkupGivesAMeaning() {
        assertEquals(true, evaluate("stock gt 0 and stock le 5", "stock", 3));
        assertEquals(true, evaluate("stock lt 5 ? true : false", "stock", 3));
    }

    @Test
    void aSelectionAndAProjectionReadTheElementsOfAList() {
        List<Item> items = List.of(new Item("A", 5), new Item("B", 50));

        assertEquals(List.of("B"), evaluate("items.?[price gt 10].![sku]", "items", items));
    }

    @Test
    void afterAResetTheSameExpressionsStillEvaluate() {
        var expression = expressions.parse("product.Name");
        Scope scope = Scope.root(TestTemplates.context(), Map.of("product", new Entity()));
        assertEquals("Shirt", expressions.evaluate(expression, scope));

        expressions.reset();

        assertEquals("Shirt", expressions.evaluate(expression, scope));
    }
}
