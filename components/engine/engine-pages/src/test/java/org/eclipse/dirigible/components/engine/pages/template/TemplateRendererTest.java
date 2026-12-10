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

import static org.eclipse.dirigible.components.engine.pages.template.TestTemplates.PROJECT;
import static org.eclipse.dirigible.components.engine.pages.template.TestTemplates.context;
import static org.eclipse.dirigible.components.engine.pages.template.TestTemplates.render;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class TemplateRendererTest {

    /** A product the way a generated entity is one: public fields. */
    public static final class Product {

        public String Name;

        public int Stock;

        public Product(String name, int stock) {
            this.Name = name;
            this.Stock = stock;
        }
    }

    @Test
    void markupOutsideTheTagsReachesTheBrowserByteForByte() {
        String markup = """
                <div x-data="{ open: false, items: [1, 2] }" @click.prevent="open = !open" :class="open && 'on'">
                  <template x-for="item in items" :key="item"><span x-text="$store.cart.label(item)"></span></template>
                  <svg x-h-icon data-link="/a.svg" role="presentation"></svg>\t<!-- kept -->
                </div>
                """;

        assertEquals(markup, render(markup, Map.of()));
    }

    @Test
    void aValueIsEscapedUnlessItIsWrittenRaw() {
        Map<String, Object> model = Map.of("name", "<b>Tom & \"Jerry's\"</b>", "html", "<em>trusted</em>");

        assertEquals(
                "<p title=\"&lt;b&gt;Tom &amp; &quot;Jerry&#39;s&quot;&lt;/b&gt;\">&lt;b&gt;Tom &amp; &quot;Jerry&#39;s&quot;&lt;/b&gt;</p>"
                        + "<div><em>trusted</em></div>",
                render("<p title=\"{{ name }}\">{{ name }}</p><div>{{{ html }}}</div>", model));
    }

    @Test
    void nothingRendersAsNothingAndADecimalWithoutAnExponent() {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("missing", null);
        model.put("price", new BigDecimal("1E+3"));
        model.put("count", 7);

        assertEquals("[] [1000] [7]", render("[{{ missing }}] [{{ price }}] [{{ count }}]", model));
    }

    @Test
    void aLoopRendersEachElementWithItsPosition() {
        String source = """
                <ul>
                  <!--ssr:for product, i of products-->
                  <li data-index="{{ i }}">{{ product.Name }}</li>
                  <!--ssr:end-->
                </ul>
                """;

        assertEquals("""
                <ul>
                  <li data-index="0">Shirt</li>
                  <li data-index="1">Hat</li>
                </ul>
                """, render(source, Map.of("products", List.of(new Product("Shirt", 3), new Product("Hat", 0)))));
    }

    @Test
    void aLoopOverNothingToShowRendersItsElse() {
        String source = "<!--ssr:for product of products-->{{ product.Name }}<!--ssr:else-->No products yet.<!--ssr:end-->";

        assertEquals("No products yet.", render(source, Map.of("products", List.of())));
    }

    @Test
    void aLoopRunsOverAnArrayAndOverTheEntriesOfAMap() {
        Map<String, Object> sizes = new LinkedHashMap<>();
        sizes.put("S", 2);
        sizes.put("M", 5);

        assertEquals("a,b,",
                render("<!--ssr:for letter of letters-->{{ letter }},<!--ssr:end-->", Map.of("letters", new String[] {"a", "b"})));
        assertEquals("1,2,", render("<!--ssr:for number of numbers-->{{ number }},<!--ssr:end-->", Map.of("numbers", new int[] {1, 2})));
        assertEquals("S=2;M=5;",
                render("<!--ssr:for size of sizes-->{{ size.key }}={{ size.value }};<!--ssr:end-->", Map.of("sizes", sizes)));
    }

    @Test
    void aLoopOverSomethingThatIsNoCollectionFailsThePage() {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("products", null);
        model.put("name", "Shirt");

        assertFails("a\n<!--ssr:for product of products-->x<!--ssr:end-->", model, 2, "is nothing");
        assertFails("<!--ssr:for letter of name-->x<!--ssr:end-->", model, 1, "a [String]");
    }

    @Test
    void theFirstConditionThatHoldsDecidesWhatIsRendered() {
        String source =
                "<!--ssr:if stock gt 5-->In stock<!--ssr:elseif stock gt 0-->Only {{ stock }} left<!--ssr:else-->Sold out<!--ssr:end-->";

        assertEquals("In stock", render(source, Map.of("stock", 9)));
        assertEquals("Only 2 left", render(source, Map.of("stock", 2)));
        assertEquals("Sold out", render(source, Map.of("stock", 0)));
    }

    @Test
    void aConditionReadsWhatIsThereAsTrue() {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("badge", "");
        model.put("tags", List.of("new"));
        model.put("discount", null);

        assertEquals("tags", render("<!--ssr:if badge-->badge<!--ssr:end--><!--ssr:if tags-->tags<!--ssr:end-->"
                + "<!--ssr:if discount-->discount<!--ssr:end-->", model));
    }

    @Test
    void aLoopVariableHidesAnOuterNameOnlyInsideItsLoop() {
        Map<String, Object> model = Map.of("item", "outer", "rows", List.of(List.of("a", "b"), List.of("c")));

        assertEquals("[a b ][c ]outer",
                render("<!--ssr:for row of rows-->[<!--ssr:for item of row-->{{ item }} <!--ssr:end-->]<!--ssr:end-->{{ item }}", model));
    }

    @Test
    void anIncludedFileSeesItsValuesAndWhatTheIncludingFileSees() {
        TestTemplates.Files files = new TestTemplates.Files().put("pages/page.ssr.html", """
                <!--ssr:for product, i of products-->
                <!--ssr:include 'pages/fragments/card.ssr.html' with product = product, first = i == 0-->
                <!--ssr:end-->
                """)
                                                             .put("pages/fragments/card.ssr.html",
                                                                     "<article class=\"{{ first ? 'lead' : '' }}\">{{ product.Name }} at {{ shop }}</article>\n");

        assertEquals("<article class=\"lead\">Shirt at Demo</article>\n<article class=\"\">Hat at Demo</article>\n",
                TestTemplates.over(files)
                             .render(PROJECT, "pages/page.ssr.html",
                                     Map.of("shop", "Demo", "products", List.of(new Product("Shirt", 3), new Product("Hat", 0))),
                                     context()));
    }

    @Test
    void aPageLandsInTheSlotsOfItsLayout() {
        TestTemplates.Files files = new TestTemplates.Files().put("pages/layout.ssr.html", """
                <html lang="{{ page.language }}">
                <head>
                <!--ssr:slot head-->
                <title>Demo</title>
                <!--ssr:end-->
                <link rel="canonical" href="{{ page.canonical }}" />
                </head>
                <body>
                <!--ssr:slot content-->
                <!--ssr:end-->
                <!--ssr:slot footer-->
                <footer>Default footer</footer>
                <!--ssr:end-->
                </body>
                </html>
                """)
                                                             .put("pages/page.ssr.html", """
                                                                     <!--ssr:layout 'pages/layout.ssr.html'-->
                                                                     <!--ssr:block head-->
                                                                     <title>{{ title }} - Demo</title>
                                                                     <!--ssr:end-->
                                                                     <h1>{{ title }}</h1>
                                                                     """);

        assertEquals("""
                <html lang="en">
                <head>
                <title>Products - Demo</title>
                <link rel="canonical" href="https://shop.example.com/products" />
                </head>
                <body>
                <h1>Products</h1>
                <footer>Default footer</footer>
                </body>
                </html>
                """, TestTemplates.over(files)
                                  .render(PROJECT, "pages/page.ssr.html", Map.of("title", "Products"), context()));
    }

    @Test
    void aBlockTheLayoutHasNoSlotForFailsThePage() {
        TestTemplates.Files files =
                new TestTemplates.Files().put("pages/layout.ssr.html", "<main><!--ssr:slot content--><!--ssr:end--></main>")
                                         .put("pages/page.ssr.html",
                                                 "<!--ssr:layout 'pages/layout.ssr.html'--><!--ssr:block sidebar-->x<!--ssr:end-->body");

        PageTemplateException failed = assertThrows(PageTemplateException.class, () -> TestTemplates.over(files)
                                                                                                    .render(PROJECT, "pages/page.ssr.html",
                                                                                                            Map.of(), context()));
        assertTrue(failed.getMessage()
                         .contains("declares no slot [sidebar]"),
                failed.getMessage());
    }

    @Test
    void aLayoutOrAnIncludeThatIsMissingNamesTheFileThatAsksForIt() {
        TestTemplates.Files files = new TestTemplates.Files().put("pages/page.ssr.html", "a\nb\n<!--ssr:include 'pages/gone.ssr.html'-->")
                                                             .put("pages/framed.ssr.html", "<!--ssr:layout 'pages/gone.ssr.html'-->x");
        PageTemplates templates = TestTemplates.over(files);

        PageTemplateException include =
                assertThrows(PageTemplateException.class, () -> templates.render(PROJECT, "pages/page.ssr.html", Map.of(), context()));
        assertEquals("/shop/pages/page.ssr.html", include.getTemplate());
        assertEquals(3, include.getLine());
        assertTrue(include.getMessage()
                          .contains("/shop/pages/gone.ssr.html"),
                include.getMessage());

        PageTemplateException layout =
                assertThrows(PageTemplateException.class, () -> templates.render(PROJECT, "pages/framed.ssr.html", Map.of(), context()));
        assertEquals("/shop/pages/framed.ssr.html", layout.getTemplate());
    }

    @Test
    void aFileThatIncludesItselfIsStopped() {
        TestTemplates.Files files = new TestTemplates.Files().put("pages/page.ssr.html", "x<!--ssr:include 'pages/page.ssr.html'-->");

        PageTemplateException failed = assertThrows(PageTemplateException.class, () -> TestTemplates.over(files)
                                                                                                    .render(PROJECT, "pages/page.ssr.html",
                                                                                                            Map.of(), context()));
        assertTrue(failed.getMessage()
                         .contains("includes itself"),
                failed.getMessage());
    }

    @Test
    void anExpressionThatFailsNamesItsFileItsLineAndItself() {
        PageTemplateException failed =
                assertFails("<h1>ok</h1>\n<p>\n{{ product.Nmae }}</p>", Map.of("product", new Product("Shirt", 1)), 3, "product.Nmae");

        assertEquals("/shop/pages/page.ssr.html", failed.getTemplate());
    }

    @Test
    void anExpressionThatFailsInsideAnIncludedFileNamesThatFile() {
        TestTemplates.Files files = new TestTemplates.Files().put("pages/page.ssr.html", "<!--ssr:include 'pages/part.ssr.html'-->")
                                                             .put("pages/part.ssr.html", "a\n{{ unknown }}");

        PageTemplateException failed = assertThrows(PageTemplateException.class, () -> TestTemplates.over(files)
                                                                                                    .render(PROJECT, "pages/page.ssr.html",
                                                                                                            Map.of(), context()));
        assertEquals("/shop/pages/part.ssr.html", failed.getTemplate());
        assertEquals(2, failed.getLine());
    }

    @Test
    void theNameOfThePageDescriptionCannotBeGivenAValue() {
        PageTemplateException failed = assertThrows(PageTemplateException.class, () -> render("x", Map.of("page", "mine")));

        assertTrue(failed.getMessage()
                         .contains("[page]"),
                failed.getMessage());
    }

    @Test
    void aViewThatIsNoPageFileIsRefusedBeforeAnythingIsRead() {
        PageTemplates templates = TestTemplates.over(new TestTemplates.Files());

        assertThrows(IllegalArgumentException.class, () -> templates.render(PROJECT, "../other/pages/page.ssr.html", Map.of(), context()));
        assertThrows(IllegalArgumentException.class, () -> templates.render(PROJECT, "pages/page.html", Map.of(), context()));
    }

    private static PageTemplateException assertFails(String source, Map<String, Object> model, int line, String reason) {
        PageTemplateException failed = assertThrows(PageTemplateException.class, () -> render(source, model));
        assertEquals(line, failed.getLine(), failed.getMessage());
        assertTrue(failed.getMessage()
                         .contains(reason),
                failed.getMessage());
        return failed;
    }
}
