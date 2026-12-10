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
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

class PageEscapesTest {

    private static final String LINE_SEPARATOR = String.valueOf((char) 0x2028);

    private static final String PARAGRAPH_SEPARATOR = String.valueOf((char) 0x2029);

    @Test
    void theFiveCharactersHtmlGivesAMeaningBecomeReferences() {
        assertEquals("&lt;a href=&quot;x&quot;&gt;Tom &amp; Jerry&#39;s&lt;/a&gt;", PageEscapes.html("<a href=\"x\">Tom & Jerry's</a>"));
    }

    @Test
    void everythingElseIsLeftAsItIs() {
        String cyrillic = "Често задавани въпроси - 20 € `{}`";

        assertSame(cyrillic, PageEscapes.html(cyrillic));
    }

    @Test
    void aJavaScriptStringIsATemplateLiteralThatNothingCanEndOrOpen() {
        assertEquals("`plain text`", PageEscapes.javaScriptString("plain text"));
        assertEquals("`It\\u0027s \\u0022quoted\\u0022`", PageEscapes.javaScriptString("It's \"quoted\""));
        assertEquals("`a\\u0060b\\u0024{c}`", PageEscapes.javaScriptString("a`b${c}"));
        assertEquals("`back\\\\slash`", PageEscapes.javaScriptString("back\\slash"));
        assertEquals("`line\\u000abreak\\u000d\\u0009`", PageEscapes.javaScriptString("line\nbreak\r\t"));
        assertEquals("`\\u2028\\u2029`", PageEscapes.javaScriptString(LINE_SEPARATOR + PARAGRAPH_SEPARATOR));
    }

    @Test
    void aJavaScriptStringHoldsNoCharacterHtmlGivesAMeaning() {
        String literal = PageEscapes.javaScriptString("</script><img src=x onerror=\"alert('x')\"> & more");

        assertEquals("`\\u003c/script\\u003e\\u003cimg src=x onerror=\\u0022alert(\\u0027x\\u0027)\\u0022\\u003e \\u0026 more`", literal);
        assertSame(literal, PageEscapes.html(literal));
    }

    @Test
    void aJavaScriptStringKeepsWhatIsNotLatin() {
        assertEquals("`Въпрос 1`", PageEscapes.javaScriptString("Въпрос 1"));
    }

    @Test
    void jsonForAPageCannotEndAScriptOrAnAttribute() {
        String safe = PageEscapes.scriptSafe("{\"name\":\"</script><b>Tom & Jerry's</b>\"}");

        assertEquals("{\"name\":\"\\u003c/script\\u003e\\u003cb\\u003eTom \\u0026 Jerry\\u0027s\\u003c/b\\u003e\"}", safe);
        assertFalse(safe.contains("<"));
    }

    @Test
    void jsonForAPageHasNoLineBreakJavaScriptWouldSee() {
        assertEquals("{\"text\":\"a\\u2028b\\u2029c\"}",
                PageEscapes.scriptSafe("{\"text\":\"a" + LINE_SEPARATOR + "b" + PARAGRAPH_SEPARATOR + "c\"}"));
    }

    @Test
    void jsonWithNothingToEscapeIsReturnedAsItIs() {
        String json = "{\"name\":\"Shirt\",\"price\":12.5,\"tags\":[\"new\"]}";

        assertSame(json, PageEscapes.scriptSafe(json));
    }
}
