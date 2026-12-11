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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

class PageFunctionsTest {

    /** Structured data the way a handler hands it over. */
    public static final class Product {

        public String name = "Tom's <shirt>";

        public BigDecimal price = new BigDecimal("12.50");
    }

    private enum Size {
        LARGE
    }

    private final PageFunctions functions = new PageFunctions(new ObjectMapper());

    private Object call(String name, Object... arguments) {
        return functions.call(name, TestTemplates.context(), arguments);
    }

    private Object callIn(Locale locale, String name, Object... arguments) {
        return functions.call(name, TestTemplates.context(locale), arguments);
    }

    @Test
    void theSetOfHelpersIsClosed() {
        for (String name : List.of("url", "asset", "file", "absolute", "t", "json", "js", "number", "money", "date")) {
            assertTrue(functions.has(name), name);
        }
        assertFalse(functions.has("exec"));
    }

    @Test
    void aLinkToAPageIsBuiltFromItsPathAndItsEncodedSegments() {
        assertEquals("/site/", call("url", "/"));
        assertEquals("/site/products", call("url", "/products"));
        assertEquals("/site/product/blue-shirt", call("url", "/product", "blue-shirt"));
        assertEquals("/site/product/a%20b%2Fc%3Fd/7", call("url", "/product", "a b/c?d", 7));
        assertEquals("/site/x", call("url", "/", "x"));
    }

    @Test
    void aLinkToAPageNeedsAPathOfTheSite() {
        assertThrows(IllegalArgumentException.class, () -> call("url"));
        assertThrows(IllegalArgumentException.class, () -> call("url", "products"));
        assertThrows(IllegalArgumentException.class, () -> call("url", 7));
        assertThrows(IllegalArgumentException.class, () -> call("url", "/product", (Object) null));
    }

    @Test
    void anAssetAndAnAbsoluteLinkGoThroughTheSite() {
        assertEquals("/files/assets/site.css", call("asset", "assets/site.css"));
        assertEquals("https://shop.example.com/products", call("absolute", "/products"));
        assertThrows(IllegalArgumentException.class, () -> call("asset"));
        assertThrows(IllegalArgumentException.class, () -> call("absolute", "/a", "/b"));
    }

    @Test
    void aPublicFileIsLinkedByItsPathInTheDocumentStore() {
        assertEquals("/stored/shop/images/logo.png", call("file", "/shop/images/logo.png"));
        assertThrows(IllegalArgumentException.class, () -> call("file"));
        assertThrows(IllegalArgumentException.class, () -> call("file", "shop/images/logo.png"));
        assertThrows(IllegalArgumentException.class, () -> call("file", "/"));
        assertThrows(IllegalArgumentException.class, () -> call("file", 7));
    }

    @Test
    void aTextIsAskedForWithItsKeyItsDefaultAndItsValues() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("count", 3);

        assertEquals("shop:title|Shop|{}", call("t", "shop:title", "Shop"));
        assertEquals("shop:left|Only {count} left|{count=3}", call("t", "shop:left", "Only {count} left", values));
        assertThrows(IllegalArgumentException.class, () -> call("t", "shop:title"));
        assertThrows(IllegalArgumentException.class, () -> call("t", "shop:title", "Shop", "not a map"));
    }

    @Test
    void jsonIsStrictJsonThatAPageCanCarry() {
        assertEquals("{\"name\":\"Tom\\u0027s \\u003cshirt\\u003e\",\"price\":12.50}", call("json", new Product()));
        assertEquals("[1,\"a\",null]", call("json", java.util.Arrays.asList(1, "a", null)));
        assertEquals("null", call("json", new Object[] {null}));
    }

    @Test
    void jsonWritesADateTheWaySearchEnginesReadIt() {
        Map<String, Object> article = new LinkedHashMap<>();
        article.put("datePublished", LocalDate.of(2026, 12, 9));
        article.put("dateModified", Instant.parse("2026-12-09T10:15:30Z"));

        assertEquals("{\"datePublished\":\"2026-12-09\",\"dateModified\":\"2026-12-09T10:15:30Z\"}", call("json", article));
    }

    @Test
    void aJavaScriptValueIsALiteralOfItsKind() {
        assertEquals("null", call("js", new Object[] {null}));
        assertEquals("true", call("js", true));
        assertEquals("7", call("js", 7));
        assertEquals("12.50", call("js", new BigDecimal("12.50")));
        assertEquals("1000", call("js", new BigDecimal("1E+3")));
        assertEquals("`It\\u0027s`", call("js", "It's"));
        assertEquals("`x`", call("js", 'x'));
        assertEquals("`LARGE`", call("js", Size.LARGE));
        assertEquals("[1,2]", call("js", List.of(1, 2)));
        assertEquals("{\"a\":\"\\u003c\"}", call("js", Map.of("a", "<")));
    }

    @Test
    void aNumberThatIsNoNumberCannotBeWrittenAsJavaScript() {
        assertThrows(IllegalArgumentException.class, () -> call("js", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> call("js", Float.POSITIVE_INFINITY));
    }

    @Test
    void aNumberIsFormattedInTheLanguageOfThePage() {
        assertEquals("1,234.5", callIn(Locale.ENGLISH, "number", 1234.5));
        assertEquals("1.234,5", callIn(Locale.GERMAN, "number", 1234.5));
        assertEquals("1234.50", callIn(Locale.ENGLISH, "number", new BigDecimal("1234.5"), "0.00"));
        assertEquals("1234,50", callIn(Locale.GERMAN, "number", new BigDecimal("1234.5"), "0.00"));
        assertEquals("", callIn(Locale.ENGLISH, "number", new Object[] {null}));
        assertThrows(IllegalArgumentException.class, () -> call("number", "12"));
        assertThrows(IllegalArgumentException.class, () -> call("number"));
    }

    @Test
    void anAmountIsFormattedWithItsCurrency() {
        assertEquals("$12.50", callIn(Locale.US, "money", new BigDecimal("12.5"), "USD"));
        String euros = (String) callIn(Locale.GERMANY, "money", new BigDecimal("1234.5"), "EUR");
        assertTrue(euros.startsWith("1.234,50") && euros.endsWith("€"), euros);
        assertEquals("", callIn(Locale.US, "money", null, "USD"));
        assertThrows(IllegalArgumentException.class, () -> call("money", 12));
        assertThrows(IllegalArgumentException.class, () -> call("money", 12, "NOT-A-CURRENCY"));
    }

    @Test
    void aDateIsFormattedInTheLanguageOfThePageOrByAPattern() {
        LocalDate day = LocalDate.of(2026, 12, 9);

        assertEquals("Dec 9, 2026", callIn(Locale.US, "date", day));
        assertEquals("09.12.2026", callIn(Locale.GERMANY, "date", day));
        assertEquals("2026-12-09", callIn(Locale.US, "date", day, "yyyy-MM-dd"));
        assertEquals("09/12/2026 10:15", callIn(Locale.US, "date", LocalDateTime.of(2026, 12, 9, 10, 15), "dd/MM/yyyy HH:mm"));
        assertEquals("", callIn(Locale.US, "date", new Object[] {null}));
        assertThrows(IllegalArgumentException.class, () -> call("date", "2026-12-09"));
    }

    @Test
    void aPointInTimeIsShownAsADateOfTheInstance() {
        Instant noon = LocalDate.of(2026, 12, 9)
                                .atTime(12, 0)
                                .atZone(java.time.ZoneId.systemDefault())
                                .toInstant();

        assertEquals("2026-12-09", callIn(Locale.US, "date", noon, "yyyy-MM-dd"));
        assertEquals("2026-12-09", callIn(Locale.US, "date", java.util.Date.from(noon), "yyyy-MM-dd"));
        assertEquals("2026-12-09", callIn(Locale.US, "date", new java.sql.Timestamp(noon.toEpochMilli()), "yyyy-MM-dd"));
    }
}
