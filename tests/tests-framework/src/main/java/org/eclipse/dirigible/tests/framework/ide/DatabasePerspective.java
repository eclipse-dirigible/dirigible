/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.tests.framework.ide;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.SelenideElement;
import com.codeborne.selenide.WebElementCondition;
import org.apache.commons.lang3.SystemUtils;
import org.eclipse.dirigible.tests.framework.browser.Browser;
import org.eclipse.dirigible.tests.framework.browser.HtmlAttribute;
import org.eclipse.dirigible.tests.framework.browser.HtmlElementType;
import org.openqa.selenium.By;
import org.openqa.selenium.Keys;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Lazy
@Component
public class DatabasePerspective {

    private static final By EXPLORER_TREE = By.id("dgDatabases");
    private static final String TREE_NODE = "#dgDatabases li.jstree-node";
    private static final String TABLES = "Tables";
    private static final WebElementCondition COLLAPSED = Condition.cssClass("jstree-closed");
    private static final WebElementCondition EXPANDED = Condition.cssClass("jstree-open");
    private static final Duration TREE_TIMEOUT = Duration.ofSeconds(60);

    private final Browser browser;

    protected DatabasePerspective(Browser browser) {
        this.browser = browser;
    }

    /** Expands the schema's node in the Explorer tree; a node that is already expanded stays so. */
    public void expandSubmenu(String schemaName) {
        focusExplorer();
        expandNode(treeNode(schemaName));
    }

    /** Expands the schema and its "Tables" node, and waits for the table to appear there. */
    public void expandTablesUntilVisible(String schemaName, String tableName) {
        expandSubmenu(schemaName);
        expandNode(treeNode(schemaName, TABLES));
        treeNode(schemaName, TABLES, tableName).shouldBe(Condition.visible, TREE_TIMEOUT);
    }

    /**
     * Makes the frame of the Explorer the current one: a tree node is then read in place, never by a
     * page reload.
     */
    private void focusExplorer() {
        browser.findElementInAllFrames(EXPLORER_TREE, Condition.visible);
    }

    /**
     * The node at a path of the Explorer tree, each segment its exact text: a schema, "Tables", a
     * table.
     */
    private static SelenideElement treeNode(String... path) {
        StringBuilder xpath = new StringBuilder("//div[@id='dgDatabases']");
        for (String text : path) {
            xpath.append("/ul/li[a[normalize-space(.)='")
                 .append(text)
                 .append("']]");
        }
        return Selenide.$x(xpath.toString());
    }

    /**
     * Expands a node by its chevron, and only when it is collapsed. A double click on the label toggles
     * the node, so it collapses one that is already expanded.
     */
    private static void expandNode(SelenideElement node) {
        node.shouldBe(Condition.visible, TREE_TIMEOUT);
        if (node.has(COLLAPSED)) {
            node.$x("./i[contains(@class, 'jstree-ocl')]")
                .click();
        }
        node.shouldHave(EXPANDED, TREE_TIMEOUT);
    }

    public void assertSubmenu(String submenu) {
        browser.assertElementExistsByTypeAndText(HtmlElementType.ANCHOR, submenu);
    }

    public void assertEmptyTable(String tableName) {
        showTableContents(tableName);
        browser.assertElementExistByAttributePatternAndText(HtmlElementType.DIV, HtmlAttribute.CLASS, "fd-message-page__title",
                "Empty result");
    }

    public void showTableContents(String tableName) {
        browser.rightClickOnElementByText(HtmlElementType.ANCHOR, tableName);
        browser.clickOnElementWithText(HtmlElementType.ANCHOR, "Show contents");
    }

    public void assertHasColumn(String columnName) {
        browser.assertElementExistsByTypeAndText(HtmlElementType.TH, columnName);
    }

    public void assertCellContent(String content) {
        browser.assertElementExistByAttributePatternAndText(HtmlElementType.DIV, HtmlAttribute.CLASS, "tdSingleLine", content);
    }

    /**
     * Reloads the Explorer tree and waits for the reloaded one. The reload arrives a few requests after
     * the click and draws every node anew, collapsed, so a node expanded before it is collapsed again.
     */
    public void refreshTables() {
        focusExplorer();
        Selenide.$(TREE_NODE)
                .shouldBe(Condition.visible, TREE_TIMEOUT);
        Selenide.executeJavaScript(
                "document.querySelectorAll('" + TREE_NODE + "').forEach(node => node.setAttribute('data-before-refresh', ''));");
        Selenide.$("button[title='Refresh']")
                .click();
        Selenide.$(TREE_NODE + "[data-before-refresh]")
                .shouldNot(Condition.exist, TREE_TIMEOUT);
        Selenide.$(TREE_NODE)
                .shouldBe(Condition.visible, TREE_TIMEOUT);
    }

    public void executeSql(String sql) {
        // Click in the editor to focus it. Does not work with browser.enterText...
        browser.clickOnElementWithExactClass(HtmlElementType.DIV, "view-line");

        selectAll();
        browser.pressKey(Keys.DELETE);

        browser.type(sql);
        selectAll();
        browser.pressKey(Keys.F8);
    }

    private void selectAll() {
        if (SystemUtils.IS_OS_MAC)
            browser.pressMultipleKeys(Keys.COMMAND, "a");
        else
            browser.pressMultipleKeys(Keys.CONTROL, "a");

    }
}

