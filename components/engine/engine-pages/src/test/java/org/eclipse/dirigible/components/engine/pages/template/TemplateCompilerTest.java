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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

class TemplateCompilerTest {

    private static final String PATH = "/shop/pages/page.ssr.html";

    private final TemplateCompiler compiler = new TemplateCompiler(new PageExpressions(new PageFunctions(new ObjectMapper())));

    private CompiledTemplate compile(String source) {
        return compiler.compile(PATH, source);
    }

    @Test
    void aConditionalKeepsItsBranchesInOrderAndItsElse() {
        CompiledTemplate compiled = compile("<!--ssr:if a-->A<!--ssr:elseif b-->B<!--ssr:else-->C<!--ssr:end-->");

        Node.If conditional = assertInstanceOf(Node.If.class, compiled.body()
                                                                      .getFirst());
        assertEquals(List.of("a", "b"), conditional.branches()
                                                   .stream()
                                                   .map(Node.Branch::source)
                                                   .toList());
        assertEquals(List.of(new Node.Text("C")), conditional.otherwise());
    }

    @Test
    void aLoopNamesItsElementItsPositionAndWhatItShowsWhenEmpty() {
        CompiledTemplate compiled = compile("<!--ssr:for product, i of catalog.products-->P<!--ssr:else-->none<!--ssr:end-->");

        Node.For loop = assertInstanceOf(Node.For.class, compiled.body()
                                                                 .getFirst());
        assertEquals("product", loop.item());
        assertEquals("i", loop.index());
        assertEquals("catalog.products", loop.source());
        assertEquals(List.of(new Node.Text("none")), loop.empty());

        Node.For plain = assertInstanceOf(Node.For.class, compile("<!--ssr:for product of products-->P<!--ssr:end-->").body()
                                                                                                                      .getFirst());
        assertNull(plain.index());
        assertTrue(plain.empty()
                        .isEmpty());
    }

    @Test
    void anIncludeCarriesItsPathAndItsValues() {
        CompiledTemplate compiled =
                compile("<!--ssr:include 'pages/fragments/card.ssr.html' with product = item, label = t('a:b', 'x, y'), eager = i lt 3-->");

        Node.Include include = assertInstanceOf(Node.Include.class, compiled.body()
                                                                            .getFirst());
        assertEquals("pages/fragments/card.ssr.html", include.path());
        assertEquals(List.of("product", "label", "eager"), include.parameters()
                                                                  .stream()
                                                                  .map(Node.Parameter::name)
                                                                  .toList());
        assertEquals("t('a:b', 'x, y')", include.parameters()
                                                .get(1)
                                                .source());
    }

    @Test
    void aPageWithALayoutContributesItsBlocksAndTheRestAsContent() {
        CompiledTemplate compiled = compile("""
                <!--ssr:layout 'pages/layout.ssr.html'-->
                <!--ssr:block head-->
                <title>T</title>
                <!--ssr:end-->
                <h1>Body</h1>
                """);

        assertEquals("pages/layout.ssr.html", compiled.layout());
        assertEquals(Set.of("head"), compiled.blocks()
                                             .keySet());
        assertEquals(List.of(new Node.Text("<title>T</title>\n")), compiled.blocks()
                                                                           .get("head"));
        assertEquals(List.of(new Node.Text("<h1>Body</h1>\n")), compiled.body());
    }

    @Test
    void aLayoutDeclaresItsSlotsWithTheirDefaults() {
        CompiledTemplate compiled =
                compile("<head><!--ssr:slot head--><title>Default</title><!--ssr:end--></head><!--ssr:slot content--><!--ssr:end-->");

        assertEquals(Set.of("head", "content"), compiled.slots());
        Node.Slot head = assertInstanceOf(Node.Slot.class, compiled.body()
                                                                   .get(1));
        assertEquals(List.of(new Node.Text("<title>Default</title>")), head.fallback());
    }

    @Test
    void aBlockThatIsNotClosedOrATagWithoutOneIsRefusedWithItsLine() {
        assertRefused("a\n<!--ssr:if x-->\nb", 2, "not closed");
        assertRefused("a\n<!--ssr:for item of items-->\nb", 2, "not closed");
        assertRefused("a\nb\n<!--ssr:end-->", 3, "no open block");
        assertRefused("<!--ssr:else-->", 1, "no open block");
        assertRefused("<!--ssr:if x-->a<!--ssr:else-->b<!--ssr:else-->c<!--ssr:end-->", 1, "cannot follow here");
        assertRefused("<!--ssr:if x-->a<!--ssr:else-->b<!--ssr:elseif y-->c<!--ssr:end-->", 1, "cannot follow here");
    }

    @Test
    void aTagWrittenWrongIsRefusedWithWhatItShouldLookLike() {
        assertRefused("<!--ssr:unless x-->a<!--ssr:end-->", 1, "is not a tag");
        assertRefused("<!--ssr:if-->a<!--ssr:end-->", 1, "needs a condition");
        assertRefused("<!--ssr:if x-->a<!--ssr:else y-->b<!--ssr:end-->", 1, "takes no condition");
        assertRefused("<!--ssr:for products-->a<!--ssr:end-->", 1, "for item of items");
        assertRefused("<!--ssr:for item, item of products-->a<!--ssr:end-->", 1, "different names");
        assertRefused("<!--ssr:for item of items-->a<!--ssr:elseif x-->b<!--ssr:end-->", 1, "no [elseif]");
        assertRefused("<!--ssr:include pages/card.ssr.html-->", 1, "include 'path'");
        assertRefused("<!--ssr:include 'pages/card.ssr.html' with product-->", 1, "name = value");
        assertRefused("<!--ssr:include 'pages/card.ssr.html' with a = 1, a = 2-->", 1, "twice");
        assertRefused("<!--ssr:slot-->a<!--ssr:end-->", 1, "needs a name");
        assertRefused("<!--ssr:slot a--><!--ssr:end--><!--ssr:slot a--><!--ssr:end-->", 1, "declared twice");
    }

    @Test
    void aPathThatIsNotAPageFileInsideTheProjectIsRefused() {
        assertRefused("<!--ssr:include 'pages/card.html'-->", 1, "*.ssr.html");
        assertRefused("<!--ssr:include '../other/pages/card.ssr.html'-->", 1, "inside its project");
        assertRefused("<!--ssr:layout 'pages//layout.ssr.html'-->", 1, "inside its project");
    }

    @Test
    void theLayoutTagComesFirstAndABlockNeedsOne() {
        assertRefused("<p>before</p>\n<!--ssr:layout 'pages/layout.ssr.html'-->", 2, "first thing");
        assertRefused("<!--ssr:layout 'pages/a.ssr.html'-->\n<!--ssr:layout 'pages/b.ssr.html'-->", 2, "first thing");
        assertRefused("<!--ssr:if x--><!--ssr:layout 'pages/a.ssr.html'--><!--ssr:end-->", 1, "first thing");
        assertRefused("a\n<!--ssr:block head-->t<!--ssr:end-->", 2, "needs a layout");
        assertRefused("<!--ssr:layout 'pages/a.ssr.html'--><!--ssr:if x--><!--ssr:block head-->t<!--ssr:end--><!--ssr:end-->", 1,
                "inside another tag");
        assertRefused("<!--ssr:layout 'pages/a.ssr.html'--><!--ssr:block a-->1<!--ssr:end--><!--ssr:block a-->2<!--ssr:end-->", 1,
                "declared twice");
        assertRefused("<!--ssr:layout 'pages/a.ssr.html'--><!--ssr:block content-->1<!--ssr:end-->outside", 0, "nothing may stand outside");
    }

    @Test
    void anExpressionThatDoesNotParseIsRefusedWhereItIsWritten() {
        assertRefused("a\n{{ product. }}", 2, "product.");
        assertRefused("<!--ssr:if a ==-->x<!--ssr:end-->", 1, "a ==");
    }

    @Test
    void whatAPageFileMayNotDoIsRefusedWhenItIsCompiled() {
        assertRefused("{{ T(java.lang.Runtime).getRuntime() }}", 1, "type reference");
        assertRefused("{{ new java.io.File('/etc/passwd').exists() }}", 1, "constructor call");
        assertRefused("{{ @dataSource }}", 1, "bean reference");
        assertRefused("{{ #product.name }}", 1, "# variable");
        assertRefused("{{ #url('/x') }}", 1, "# function");
        assertRefused("{{ product.name = 'x' }}", 1, "assignment");
        assertRefused("<!--ssr:if items.?[#other gt 1].size() gt 0-->x<!--ssr:end-->", 1, "# variable");
    }

    @Test
    void theTwoVariablesTheLanguageBindsItselfAreAllowed() {
        compile("{{ items.?[#this gt 1].size() }} {{ #root.items.size() }}");
    }

    private void assertRefused(String source, int line, String reason) {
        PageTemplateException refused = assertThrows(PageTemplateException.class, () -> compile(source));
        assertEquals(line, refused.getLine(), refused.getMessage());
        assertEquals(PATH, refused.getTemplate());
        assertTrue(refused.getMessage()
                          .contains(reason),
                refused.getMessage());
    }
}
