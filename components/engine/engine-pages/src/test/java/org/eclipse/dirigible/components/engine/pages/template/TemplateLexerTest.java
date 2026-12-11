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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class TemplateLexerTest {

    private static final String PATH = "/shop/pages/page.ssr.html";

    private static List<Token> tokenize(String source) {
        return TemplateLexer.tokenize(PATH, source);
    }

    @Test
    void markupWithoutTagsIsOneTokenExactlyAsWritten() {
        String markup = "<div x-data=\"{ open: false }\" @click=\"open = !open\">\n  <span x-text=\"$store.cart.count\"></span>\n</div>\n";

        assertEquals(List.of(new Token.Text(markup)), tokenize(markup));
    }

    @Test
    void anInterpolationIsEscapedOrRawByItsBraces() {
        assertEquals(
                List.of(new Token.Text("<p>"), new Token.Print("product.name", false, 1), new Token.Text("</p><div>"),
                        new Token.Print("product.descriptionHtml", true, 1), new Token.Text("</div>")),
                tokenize("<p>{{ product.name }}</p><div>{{{ product.descriptionHtml }}}</div>"));
    }

    @Test
    void anInterpolationEndsAtItsOwnBracesNotAtThoseOfAStringOrAMap() {
        assertEquals(List.of(new Token.Print("t('k', 'Only {count} left }}', {count: n})", false, 1)),
                tokenize("{{ t('k', 'Only {count} left }}', {count: n}) }}"));
        assertEquals(List.of(new Token.Print("{a: {b: 1}}.a.b", false, 1)), tokenize("{{ {a: {b: 1}}.a.b }}"));
    }

    @Test
    void aTagEndsAtItsCommentEndNotAtOneInsideAString() {
        assertEquals(
                List.of(new Token.Text("a "), new Token.Tag("if", "label == '-->'", 1), new Token.Text(" b "), new Token.Tag("end", "", 1)),
                tokenize("a <!--ssr:if label == '-->'--> b <!--ssr:end-->"));
    }

    @Test
    void aLineOfControlTagsAloneIsRemovedWithItsLineBreak() {
        String source = "<ul>\n  <!--ssr:for item of items-->\n  <li>{{ item }}</li>\n  <!--ssr:end-->\n</ul>\n";

        assertEquals(List.of(new Token.Text("<ul>\n"), new Token.Tag("for", "item of items", 2), new Token.Text("  <li>"),
                new Token.Print("item", false, 3), new Token.Text("</li>\n"), new Token.Tag("end", "", 4), new Token.Text("</ul>\n")),
                tokenize(source));
    }

    @Test
    void aLineOfControlTagsIsRemovedWithAWindowsLineBreakToo() {
        assertEquals(List.of(new Token.Text("a\r\n"), new Token.Tag("if", "x", 2), new Token.Text("b\r\n"), new Token.Tag("end", "", 4)),
                tokenize("a\r\n<!--ssr:if x-->\r\nb\r\n<!--ssr:end-->\r\n"));
    }

    @Test
    void aTagSharingItsLineWithMarkupLeavesTheLineAsItIs() {
        assertEquals(List.of(new Token.Text("<p>"), new Token.Tag("if", "x", 1), new Token.Text("yes"), new Token.Tag("end", "", 1),
                new Token.Text("</p>\n")), tokenize("<p><!--ssr:if x-->yes<!--ssr:end--></p>\n"));
    }

    @Test
    void aLineWithAnInterpolationIsNeverRemoved() {
        assertEquals(
                List.of(new Token.Text("  "), new Token.Tag("if", "x", 1), new Token.Text(" "), new Token.Print("x", false, 1),
                        new Token.Text(" "), new Token.Tag("end", "", 1), new Token.Text("\n")),
                tokenize("  <!--ssr:if x--> {{ x }} <!--ssr:end-->\n"));
    }

    @Test
    void severalControlTagsMayShareARemovedLine() {
        assertEquals(List.of(new Token.Tag("end", "", 1), new Token.Tag("if", "y", 1), new Token.Text("b\n")),
                tokenize("  <!--ssr:end--> <!--ssr:if y-->  \nb\n"));
    }

    @Test
    void aNoteEmitsNothingWhateverItSays() {
        assertEquals(List.of(new Token.Text("a\nb\n")), tokenize("a\n<!--ssr:note don't ship this: \"internal\" -->\nb\n"));
    }

    @Test
    void aRawBlockReachesTheBrowserUntouched() {
        assertEquals(List.of(new Token.Text("<script>\nconst t = `{{ kept }}`; <!--ssr:if x-->\n</script>\n")),
                tokenize("<script>\n<!--ssr:raw-->\nconst t = `{{ kept }}`; <!--ssr:if x-->\n<!--ssr:end-->\n</script>\n"));
    }

    @Test
    void anOrdinaryCommentIsMarkup() {
        assertEquals(List.of(new Token.Text("<!-- a comment --><p></p>")), tokenize("<!-- a comment --><p></p>"));
    }

    @Test
    void aTokenKnowsTheLineItStartsOn() {
        List<Token> tokens = tokenize("one\ntwo {{ a }}\n\n<p><!--ssr:if\n  b--></p>");

        assertEquals(new Token.Print("a", false, 2), tokens.get(1));
        assertEquals(new Token.Tag("if", "b", 4), tokens.get(3));
    }

    @Test
    void whatIsNotClosedIsRefusedWithItsLine() {
        assertRefused("a\n{{ product.name", 2, "not closed");
        assertRefused("a\n\n<!--ssr:if x", 3, "not closed");
        assertRefused("<!--ssr:raw-->\nabc", 1, "raw block is not closed");
        assertRefused("{{ 'unfinished }}", 1, "not closed");
        assertRefused("{{ a } }}", 1, "not closed");
    }

    @Test
    void anEmptyInterpolationOrATagWithoutAKeywordIsRefused() {
        assertRefused("{{  }}", 1, "empty");
        assertRefused("<!--ssr: -->", 1, "keyword");
        assertRefused("<!--ssr:raw now-->x<!--ssr:end-->", 1, "no arguments");
    }

    private static void assertRefused(String source, int line, String reason) {
        PageTemplateException refused = assertThrows(PageTemplateException.class, () -> tokenize(source));
        assertEquals(line, refused.getLine());
        assertEquals(PATH, refused.getTemplate());
        assertTrue(refused.getMessage()
                          .contains(reason),
                refused.getMessage());
    }
}
