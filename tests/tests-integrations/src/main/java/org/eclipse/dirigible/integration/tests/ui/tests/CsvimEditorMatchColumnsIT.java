/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.ide.Workbench;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.CollectionCondition;
import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;

/**
 * The CSVIM view shows the two settings the import honours beside the others (#9605): whether an
 * existing row is updated ({@code upsert}) and the columns a row is matched by ({@code keyColumns},
 * #9595), picked from the CSV header so a column the file does not have cannot be chosen.
 */
class CsvimEditorMatchColumnsIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "CsvimEditorMatchColumnsIT";
    private static final String CSVIM = "currencies-bg.csvim";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/workspace/" + PROJECT;

    /** The shape the intent generates for a language seed (#9595). */
    private static final String CSVIM_SOURCE = """
            {
              "files": [
                {
                  "table": "SHOP_CURRENCY_LANG",
                  "schema": "PUBLIC",
                  "file": "/%s/currencies-bg.csv",
                  "header": true,
                  "useHeaderNames": true,
                  "delimField": ",",
                  "delimEnclosing": "\\"",
                  "distinguishEmptyFromNull": true,
                  "upsert": true,
                  "keyColumns": ["Id", "Language"],
                  "version": "1.0"
                }
              ]
            }
            """.formatted(PROJECT);

    @Autowired
    private IRepository repository;

    @Test
    void the_view_shows_upsert_and_the_match_columns_picked_from_the_header() {
        repository.createResource(PROJECT_PATH + "/currencies-bg.csv", "Id,Name,Language\n1,Евро,bg\n".getBytes(StandardCharsets.UTF_8));
        repository.createResource(PROJECT_PATH + "/" + CSVIM, CSVIM_SOURCE.getBytes(StandardCharsets.UTF_8));

        Workbench workbench = ide.openWorkbench();
        workbench.openFile(PROJECT, CSVIM);
        browser.findElementInAllFrames(By.xpath("//label[normalize-space(.)='Match rows by:' or normalize-space(.)='Match rows by']"),
                Condition.visible);

        // the options are exactly the header's columns, the file's key columns ticked
        Selenide.$$(By.cssSelector("[id^='idMatch'] + label"))
                .shouldHave(CollectionCondition.exactTexts("Id", "Name", "Language"), Duration.ofSeconds(10));
        assertTrue(checked("idMatch0"), "Id");
        assertFalse(checked("idMatch1"), "Name");
        assertTrue(checked("idMatch2"), "Language");
        assertTrue(checked("idUpsert"), "upsert");

        // ticking a column writes it, clearing every column removes the key
        Selenide.$(By.xpath("//button[normalize-space(.)='Edit']"))
                .click();
        label("idMatch1").click();
        assertTrue(checked("idMatch1"), "ticking Name in edit mode");
        save();
        assertSaved(saved -> saved.contains("\"keyColumns\": [\n        \"Id\",\n        \"Language\",\n        \"Name\"\n      ]"));
        for (String id : List.of("idMatch0", "idMatch1", "idMatch2")) {
            label(id).click();
        }
        label("idUpsert").click();
        save();
        assertSaved(saved -> !saved.contains("keyColumns") && saved.contains("\"upsert\": false"));
    }

    private static boolean checked(String id) {
        return Boolean.TRUE.equals(Selenide.executeJavaScript("return document.getElementById(arguments[0]).checked;", id));
    }

    private static com.codeborne.selenide.SelenideElement label(String id) {
        return Selenide.$(By.cssSelector("label[for='" + id + "']"));
    }

    /**
     * The editor's save shortcut, dispatched to its document: a real Cmd+S is taken by the browser
     * itself on macOS before the page sees it. The shortcut reads the key code and the modifier the
     * editor maps Ctrl to on the platform (Cmd on macOS).
     */
    private static void save() {
        Selenide.executeJavaScript("var mac = navigator.userAgent.indexOf('Mac') >= 0;"
                + "var e = new KeyboardEvent('keydown', { key: 's', metaKey: mac, ctrlKey: !mac, bubbles: true });"
                + "Object.defineProperty(e, 'which', { get: function () { return 83; } });" + "document.dispatchEvent(e);");
    }

    private void assertSaved(java.util.function.Predicate<String> expected) {
        String saved = "";
        for (int i = 0; i < 30; i++) {
            saved = new String(repository.getResource(PROJECT_PATH + "/" + CSVIM)
                                         .getContent(),
                    StandardCharsets.UTF_8);
            if (expected.test(saved)) {
                return;
            }
            Selenide.sleep(500);
        }
        fail("the saved .csvim is not as expected: " + saved);
    }
}
