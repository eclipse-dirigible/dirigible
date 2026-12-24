/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.parsers.document.renderer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.parsers.document.Node;
import org.eclipse.dirigible.parsers.document.binding.DataBinder;
import org.eclipse.dirigible.parsers.document.layout.LayoutException;
import org.eclipse.dirigible.parsers.document.parser.DocumentParser;
import org.junit.Test;

public class XslFoRendererTest {

    private final DocumentParser parser = new DocumentParser();
    private final DataBinder binder = new DataBinder();
    private final XslFoRenderer renderer = new XslFoRenderer();

    private String renderTemplate(String template, Map<String, Object> data) {
        Node bound = binder.bind(parser.parse(template), data);
        return renderer.renderBound(bound);
    }

    private String renderTemplate(String template, Map<String, Object> data, ImageResolver imageResolver) {
        Node bound = binder.bind(parser.parse(template), data);
        return new XslFoRenderer(imageResolver).renderBound(bound);
    }

    @Test
    public void emitsASelfContainedStylesheetWithPageGeometry() {
        String fo =
                renderTemplate("<document><page width=\"595\" height=\"842\" padding=\"40\"><text>Hi</text></page></document>", Map.of());
        assertTrue(fo.startsWith("<?xml version=\"1.0\""));
        assertTrue(fo.contains("<xsl:template match=\"/\">"));
        assertTrue(fo.contains("page-width=\"595pt\""));
        assertTrue(fo.contains("page-height=\"842pt\""));
        assertTrue(fo.contains("margin=\"40pt\""));
        assertTrue(fo.contains("<fo:block>Hi</fo:block>"));
    }

    @Test
    public void defaultsToA4WithoutAPageNode() {
        String fo = renderTemplate("<document><text>Hi</text></document>", Map.of());
        assertTrue(fo.contains("page-width=\"595pt\""));
        assertTrue(fo.contains("page-height=\"842pt\""));
    }

    @Test
    public void rendersTextStylesAndAlignment() {
        String fo = renderTemplate("<document><text align=\"right\" style=\"title\">Sales Invoice</text></document>", Map.of());
        assertTrue(fo.contains("text-align=\"right\""));
        assertTrue(fo.contains("font-size=\"18pt\" font-weight=\"bold\""));
        assertTrue(fo.contains(">Sales Invoice</fo:block>"));
    }

    @Test
    public void rendersFieldsAsLabelValue() {
        String fo = renderTemplate("<document><field label=\"Invoice No\">{{n}}</field></document>", Map.of("n", "SI-1"));
        assertTrue(fo.contains("<fo:inline font-weight=\"bold\">Invoice No: </fo:inline>SI-1"));
    }

    @Test
    public void rendersDataTableWithHeaderAndProportionalColumns() {
        String fo = renderTemplate("""
                <document>
                    <table source="items">
                        <column width="3*" label="Description">{{description}}</column>
                        <column width="*" align="right" label="Amount">{{amount}}</column>
                    </table>
                </document>
                """, Map.of("items", List.of(Map.of("description", "Widget", "amount", "10.00"))));
        assertTrue(fo.contains("proportional-column-width(3)"));
        assertTrue(fo.contains("proportional-column-width(1)"));
        assertTrue(fo.contains("<fo:table-header>"));
        assertTrue(fo.contains(">Description</fo:block>"));
        assertTrue(fo.contains(">Widget</fo:block>"));
        assertTrue(fo.contains("text-align=\"right\">10.00</fo:block>"));
    }

    @Test
    public void filteredTablesRenderOnlyTheirMatchingRows() {
        // one fed collection, two purpose-grouped tables (the payslip / journal two-column shape)
        String fo = renderTemplate("""
                <document>
                    <table source="items" filter="kind" match="EARNING">
                        <column label="Earnings">{{name}}</column>
                    </table>
                    <table source="items" filter="kind" match="DEDUCTION | TAX">
                        <column label="Deductions">{{name}}</column>
                    </table>
                </document>
                """, Map.of("items", List.of(Map.of("kind", "EARNING", "name", "Base pay"),
                Map.of("kind", "DEDUCTION", "name", "Pension fund"), Map.of("kind", "TAX", "name", "Income tax"))));
        assertTrue(fo.contains(">Base pay</fo:block>"));
        assertTrue(fo.contains(">Pension fund</fo:block>"));
        assertTrue(fo.contains(">Income tax</fo:block>"));
        // the earnings table precedes the deductions table, and no row leaks across the filters
        assertTrue(fo.indexOf("Base pay") < fo.indexOf("Pension fund"));
        assertEquals(1, fo.split("Base pay", -1).length - 1);
        assertEquals(1, fo.split("Pension fund", -1).length - 1);
    }

    @Test
    public void groupedTableRendersTheTaxBaseAndVatPerRate() {
        // the totals block of an invoice with lines at two VAT rates: one row per rate, VAT per line summed
        String fo = renderTemplate("""
                <document>
                    <table source="items" groupBy="VatRate">
                        <column label="Rate">{{VatRate:0.##}}%</column>
                        <column label="Tax base" align="right">{{sum(Net)}}</column>
                        <column label="VAT" align="right">{{sum(Vat)}}</column>
                    </table>
                    <total align="right">{{document.Total}}</total>
                </document>
                """, Map.of("document", Map.of("Total", 54.85), "items", List.of(Map.of("VatRate", 20.0, "Net", 10.0, "Vat", 2.0),
                Map.of("VatRate", 9.0, "Net", 22.8, "Vat", 2.05), Map.of("VatRate", 20.0, "Net", 15.0, "Vat", 3.0))));
        assertTrue(fo.contains(">9%</fo:block>"));
        assertTrue(fo.contains(">22.80</fo:block>"));
        assertTrue(fo.contains(">2.05</fo:block>"));
        assertTrue(fo.contains(">20%</fo:block>"));
        assertTrue(fo.contains(">25.00</fo:block>"));
        assertTrue(fo.contains(">5.00</fo:block>"));
        assertTrue(fo.contains("54.85"));
        // one row per rate, ascending, and each line counted once
        assertTrue(fo.indexOf(">9%</fo:block>") < fo.indexOf(">20%</fo:block>"));
        assertEquals(1, fo.split(">20%</fo:block>", -1).length - 1);
    }

    private static final String GOODS_RECEIPT_TABLE = """
            <document>
                <table source="items"%s>
                    <column width="3*" label="Name">{{Name}}</column>
                    <column width="*" align="right" label="Qty">{{Quantity}}</column>
                    <column width="*" align="right" label="Unit Price">{{Price}}</column>
                    <column width="*" align="right" label="VAT %%">{{VatRate}}</column>
                    <column width="*" align="right" label="Net">{{Net}}</column>
                    <column width="*" align="right" label="VAT">{{Vat}}</column>
                    <column width="*" align="right" label="Total">{{Total}}</column>
                </table>
            </document>
            """;

    private static Map<String, Object> goodsReceiptItem(String total) {
        return Map.of("items", List.of(Map.of("Name", "Hex bolt M8 x 40, zinc plated", "Quantity", "200", "Price", "0.35", "VatRate", "20",
                "Net", "70.00", "Vat", "14.00", "Total", total)));
    }

    @Test
    public void aTableWhoseContentFitsKeepsTheBodySize() {
        // A Goods Receipt's seven columns hold short figures that fit at 10pt - the column count alone
        // used to print them at 6pt (#8321).
        String fo = renderTemplate(GOODS_RECEIPT_TABLE.formatted(""), goodsReceiptItem("1 254.00"));
        assertTrue(fo.contains("width=\"100%\" space-after=\"8pt\" font-size=\"10pt\""));
    }

    @Test
    public void aFigureTooWideForItsColumnScalesTheTableDown() {
        // a figure is never wrapped at its grouping space, so the table shrinks until it fits
        String fo = renderTemplate(GOODS_RECEIPT_TABLE.formatted(""), goodsReceiptItem("123 456.00"));
        assertTrue(fo.contains("width=\"100%\" space-after=\"8pt\" font-size=\"9pt\""));
    }

    @Test
    public void theAutomaticSizeNeverDropsBelowEightPoints() {
        String nineColumns = renderTemplate("""
                <document>
                    <table source="items">
                        <column label="C1">{{c}}</column>
                        <column label="C2">{{c}}</column>
                        <column label="C3">{{c}}</column>
                        <column label="C4">{{c}}</column>
                        <column label="C5">{{c}}</column>
                        <column label="C6">{{c}}</column>
                        <column label="C7">{{c}}</column>
                        <column label="C8">{{c}}</column>
                        <column label="C9">{{c}}</column>
                    </table>
                </document>
                """, Map.of("items", List.of(Map.of("c", "1 234 567.89"))));
        assertTrue(nineColumns.contains("width=\"100%\" space-after=\"8pt\" font-size=\"8pt\""));
    }

    @Test
    public void aTableInARowScalesByItsColumnCount() {
        // inside a row the table's width is not known, so the size drops a point per column beyond three
        String fo = renderTemplate("""
                <document>
                    <row>
                        <table source="items">
                            <column>{{a}}</column>
                            <column>{{a}}</column>
                            <column>{{a}}</column>
                            <column>{{a}}</column>
                            <column>{{a}}</column>
                        </table>
                    </row>
                </document>
                """, Map.of("items", List.of(Map.of("a", "1"))));
        assertTrue(fo.contains("width=\"100%\" space-after=\"8pt\" font-size=\"8pt\""));
    }

    @Test
    public void fontSizeOnATableReplacesTheAutomaticSize() {
        Map<String, Object> data = goodsReceiptItem("1 234 567.89");
        assertTrue(renderTemplate(GOODS_RECEIPT_TABLE.formatted(""), data).contains("space-after=\"8pt\" font-size=\"8pt\""));
        assertTrue(
                renderTemplate(GOODS_RECEIPT_TABLE.formatted(" fontSize=\"10\""), data).contains("space-after=\"8pt\" font-size=\"10pt\""));
        assertTrue(renderTemplate(GOODS_RECEIPT_TABLE.formatted(" fontSize=\"7.5pt\""), data).contains(
                "space-after=\"8pt\" font-size=\"7.5pt\""));
    }

    @Test
    public void invalidTableFontSizeFailsWithTheAttributePosition() {
        for (String invalid : List.of("big", "0", "-9", "50%")) {
            try {
                renderTemplate(
                        "<document>\n  <table source=\"items\" fontSize=\"" + invalid + "\"><column>{{a}}</column></table>\n</document>",
                        Map.of("items", List.of(Map.of("a", "1"))));
                fail("Expected LayoutException for fontSize '" + invalid + "'");
            } catch (LayoutException e) {
                assertEquals(2, e.getPosition()
                                 .line());
                assertEquals(25, e.getPosition()
                                  .column());
            }
        }
    }

    @Test
    public void percentAndPixelColumnWidthsAreEmitted() {
        String fo = renderTemplate("""
                <document>
                    <table source="items">
                        <column width="45%">{{a}}</column>
                        <column width="100px">{{b}}</column>
                    </table>
                </document>
                """, Map.of("items", List.of(Map.of("a", "x", "b", "y"))));
        assertTrue(fo.contains("column-width=\"45%\""));
        assertTrue(fo.contains("column-width=\"100pt\""));
    }

    @Test
    public void tableWithoutRowsIsSkipped() {
        String fo = renderTemplate("<document><table source=\"missing\"><column label=\"X\">{{x}}</column></table></document>", Map.of());
        assertFalse(fo.contains("<fo:table "));
    }

    @Test
    public void tableWithoutColumnsIsSkipped() {
        String fo = renderTemplate("<document><text>Kept</text><table source=\"items\"></table></document>",
                Map.of("items", List.of(Map.of("name", "Widget"))));
        assertFalse(fo.contains("<fo:table "));
        assertTrue(fo.contains(">Kept</fo:block>"));
    }

    @Test
    public void freeStandingRowBecomesASingleRowTable() {
        String fo = renderTemplate(
                "<document><row><stack flex=\"2\"><text>L</text></stack><stack flex=\"1\"><text>R</text></stack></row></document>",
                Map.of());
        assertTrue(fo.contains("proportional-column-width(2)"));
        assertTrue(fo.contains("<fo:table-row>"));
        assertEquals(2, fo.split("<fo:table-cell>", -1).length - 1);
    }

    @Test
    public void escapesXmlSpecialCharacters() {
        String fo = renderTemplate("<document><text>Fruit & Veg &lt;fresh&gt;</text></document>", Map.of());
        assertTrue(fo.contains("Fruit &amp; Veg &lt;fresh&gt;"));
    }

    @Test
    public void rendersLineSpaceTotalAndImage() {
        String fo = renderTemplate("""
                <document>
                    <line/>
                    <space height="20"/>
                    <total align="right">{{t}}</total>
                    <image src="{{logo}}" width="120"/>
                </document>
                """, Map.of("t", "302.00", "logo", "/logo.png"));
        assertTrue(fo.contains("leader-pattern=\"rule\""));
        assertTrue(fo.contains("space-after=\"20pt\""));
        assertTrue(fo.contains("font-size=\"12pt\" font-weight=\"bold\" space-before=\"6pt\">302.00</fo:block>"));
        assertTrue(fo.contains("<fo:external-graphic src=\"/logo.png\" content-width=\"120pt\"/>"));
    }

    @Test
    public void salesInvoiceSampleRendersEndToEnd() throws Exception {
        String template = new String(getClass().getResourceAsStream("/templates/sales-invoice.print")
                                               .readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        Map<String, Object> data = Map.of("company", Map.of("name", "ACME", "logo", "/logo.png", "address", "Main St 1"), "invoice",
                Map.of("number", "SI00000001", "date", "2026-07-02", "dueDate", "2026-07-16", "subtotal", "260.00", "vat", "52.00", "total",
                        "302.00", "hasDiscount", false, "items",
                        List.of(Map.of("description", "Widget", "quantity", "2", "price", "100.00", "amount", "240.00"))),
                "customer", Map.of("name", "John Doe", "address", "Elm St 2", "vatNumber", "BG123"), "page", 1, "pages", 1);
        String fo = renderTemplate(template, data);
        assertTrue(fo.contains("SI00000001"));
        assertTrue(fo.contains(">Widget</fo:block>"));
        assertTrue(fo.contains("302.00"));
        assertFalse("discount line must be dropped", fo.contains("Discount"));
        assertFalse("no unresolved placeholders may leak", fo.contains("{{"));
    }

    /**
     * Without a host resolver every source is emitted as authored - the library reads no storage of its
     * own.
     */
    @Test
    public void resolvesAnImageSourceThroughTheHostResolver() {
        String fo = renderTemplate("<document><image src=\"{{logo}}\" width=\"120\"/></document>", Map.of("logo", "Templates/logo.png"),
                source -> "data:image/png;base64,QUJD");
        assertTrue(fo.contains("<fo:external-graphic src=\"data:image/png;base64,QUJD\" content-width=\"120pt\"/>"));
    }

    /**
     * A source the host declines renders NOTHING - not an empty block, not a placeholder. A printed
     * business document whose logo is missing is correct output; a broken-image box is not.
     */
    @Test
    public void anImageTheResolverDeclinesRendersNothing() {
        String fo = renderTemplate("<document><text>Kept</text><image src=\"{{logo}}\"/></document>", Map.of("logo", "Templates/logo.png"),
                source -> null);
        assertFalse("no graphic may be emitted", fo.contains("external-graphic"));
        assertTrue("the rest of the document still renders", fo.contains(">Kept</fo:block>"));
    }

    @Test
    public void sizesAnImageByBothHints() {
        String fo = renderTemplate("<document><image src=\"/logo.png\" width=\"120\" height=\"60\"/></document>", Map.of());
        assertTrue(fo.contains("content-width=\"120pt\""));
        assertTrue(fo.contains("content-height=\"60pt\""));
    }

    @Test
    public void anImageWithNoSizeHintKeepsItsIntrinsicSize() {
        String fo = renderTemplate("<document><image src=\"/logo.png\"/></document>", Map.of());
        assertTrue(fo.contains("<fo:external-graphic src=\"/logo.png\"/>"));
    }

    /** The acceptance case of #8610: the line-number column of an items table. */
    @Test
    public void rendersTheRowOrdinalColumnOfAnItemsTable() {
        String fo = renderTemplate("""
                <document>
                    <table source="items">
                        <column width="24" label="№">{{__index}}</column>
                        <column width="*" label="Item">{{name}}</column>
                    </table>
                </document>
                """, Map.of("items", List.of(Map.of("name", "Widget"), Map.of("name", "Gadget"))));
        assertTrue(fo.contains("<fo:table-column column-width=\"24pt\"/>"));
        assertTrue(fo.contains(">№</fo:block>"));
        assertTrue(fo, fo.contains(
                "<fo:table-cell padding=\"2pt\"><fo:block>1</fo:block></fo:table-cell>\n<fo:table-cell padding=\"2pt\"><fo:block>Widget</fo:block>"));
        assertTrue(fo, fo.contains(
                "<fo:table-cell padding=\"2pt\"><fo:block>2</fo:block></fo:table-cell>\n<fo:table-cell padding=\"2pt\"><fo:block>Gadget</fo:block>"));
    }

    private static final String ZWSP = "\u200B";

    /** The acceptance case of #9625: the name breaks in its column and the table keeps its size. */
    @Test
    public void aWordWiderThanItsColumnBreaksInsideItAndDoesNotShrinkTheTable() {
        String name = "Стоманена".repeat(22);
        String fo = renderTemplate(GOODS_RECEIPT_TABLE.formatted(""), Map.of("items", List.of(Map.of("Name", name, "Total", "1 254.00"))));
        assertTrue(fo.contains(">" + String.join(ZWSP, name.split("")) + "</fo:block>"));
        assertTrue(fo.contains(">1 254.00</fo:block>"));
        assertTrue(fo.contains("width=\"100%\" space-after=\"8pt\" font-size=\"10pt\""));
    }

    @Test
    public void aWordInARowBreaksToTheWidthAndFontOfItsPlace() {
        // 515pt between the margins: 100pt for the code, the rest for the note
        String word = "abcdefghijklmnopqrst"; // 11.2em: 112pt at 10pt, 90pt at 8pt
        String broken = String.join(ZWSP, word.split(""));
        String row = "<row><stack width=\"100\"><field label=\"Code\">{{w}}</field></stack><text>{{w}}</text></row>";

        String body = renderTemplate("<document>" + row + "</document>", Map.of("w", word));
        assertTrue(body, body.contains("Code: </fo:inline>" + broken + "</fo:block>"));
        assertTrue(body, body.contains("<fo:block>" + word + "</fo:block>"));

        String footer = renderTemplate("<document><footer>" + row + "</footer></document>", Map.of("w", word));
        assertFalse("the footer prints at 8pt, where the word fits", footer.contains(ZWSP));

        String title = renderTemplate("<document><row><text style=\"title\" width=\"150\">{{w}}</text><text>x</text></row></document>",
                Map.of("w", word));
        assertTrue(title, title.contains(">" + broken + "</fo:block>"));
    }

    @Test
    public void aTableInARowBreaksItsWordsToItsOwnColumns() {
        String fo = renderTemplate(
                "<document><row><table width=\"200\" source=\"items\"><column width=\"*\">{{a}}</column><column width=\"*\">{{b}}</column></table><text>x</text></row></document>",
                Map.of("items", List.of(Map.of("a", "abcdefghijklmnopqrst", "b", "abcdefgh"))));
        assertTrue(fo, fo.contains(">" + String.join(ZWSP, "abcdefghijklmnopqrst".split("")) + "</fo:block>"));
        assertTrue(fo, fo.contains(">abcdefgh</fo:block>"));
    }
}
