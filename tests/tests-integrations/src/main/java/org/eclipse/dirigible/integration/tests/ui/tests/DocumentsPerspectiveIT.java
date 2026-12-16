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

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;

/**
 * The Documents perspective's write actions, driven the way a person does it. The perspective's
 * delete sent its list of paths without a JSON content type, which the endpoint answers with a 400
 * and no item is removed (#9400) - invisible to {@code DocumentsApiIT}, which calls the endpoint
 * with the header the view lacked.
 */
public class DocumentsPerspectiveIT extends UserInterfaceIntegrationTest {

    private static final String BASE = "/services/documents";

    private static final String FILE_NAME = "documents-perspective-it.txt";

    private static final String RENAME_FROM = "documents-rename-from.txt";

    private static final String RENAME_TO = "documents-rename-to.txt";

    private static final String EXISTING_FOLDER = "DocumentsExistingFolder";

    private static final String GONE_FILE = "documents-gone.txt";

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void deletingAFileFromTheRowMenuRemovesIt() {
        restAssuredExecutor.execute(
                () -> given().multiPart("file", FILE_NAME, "to be deleted".getBytes(StandardCharsets.UTF_8), "text/plain")
                             .when()
                             .post(BASE + "?path=/")
                             .then()
                             .statusCode(200));

        ide.openIde();
        browser.clickOnElementById("perspective-documentStorage");

        By rowMenu = By.xpath("//tr[contains(normalize-space(.), '" + FILE_NAME + "')]//button[contains(@aria-label, 'context menu')]");
        browser.findElementInAllFrames(rowMenu, Condition.visible)
               .click();
        browser.findElementInAllFrames(By.xpath("//li[.//*[normalize-space(text())='Delete'] or @title='Delete']"), Condition.visible)
               .click();
        browser.findElementInAllFrames(By.xpath("//button[normalize-space(.)='Delete']"), Condition.visible)
               .click();

        restAssuredExecutor.execute(() -> given().when()
                                                 .get(BASE)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("children.name", not(hasItem(FILE_NAME))),
                TIMEOUT.toSeconds());
    }

    /**
     * A refused rename shows the server's sentence - not a generic "check the console" line, and not
     * the target name in place of the item the person acted on.
     */
    @Test
    void aRefusedRenameShowsWhyAndLeavesBothFilesInPlace() {
        for (String name : new String[] {RENAME_FROM, RENAME_TO}) {
            restAssuredExecutor.execute(() -> given().multiPart("file", name, "content".getBytes(StandardCharsets.UTF_8), "text/plain")
                                                     .when()
                                                     .post(BASE + "?path=/")
                                                     .then()
                                                     .statusCode(200));
        }

        ide.openIde();
        browser.clickOnElementById("perspective-documentStorage");

        By rowMenu = By.xpath("//tr[contains(normalize-space(.), '" + RENAME_FROM + "')]//button[contains(@aria-label, 'context menu')]");
        browser.findElementInAllFrames(rowMenu, Condition.visible)
               .click();
        browser.findElementInAllFrames(By.xpath("//li[.//*[normalize-space(text())='Rename'] or @title='Rename']"), Condition.visible)
               .click();
        browser.findElementInAllFrames(By.xpath("//*[contains(@class, 'fd-dialog')]//input[@type='text']"), Condition.visible)
               .setValue(RENAME_TO);
        browser.findElementInAllFrames(By.xpath("//button[normalize-space(.)='OK']"), Condition.visible)
               .click();

        browser.findElementInAllFrames(By.xpath("//*[text()[contains(., 'An item named " + RENAME_TO + " already exists')]]"),
                Condition.visible);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(BASE)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("children.name", hasItems(RENAME_FROM, RENAME_TO)));
    }

    /** A refused New folder shows the server's sentence where the person can read it. */
    @Test
    void aRefusedNewFolderShowsWhyOnScreen() {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"parentFolder\":\"/\",\"name\":\"" + EXISTING_FOLDER + "\"}")
                                                 .when()
                                                 .post(BASE + "/folder")
                                                 .then()
                                                 .statusCode(200));

        ide.openIde();
        browser.clickOnElementById("perspective-documentStorage");

        browser.findElementInAllFrames(By.xpath("//button[contains(@aria-label, 'New') and contains(@aria-label, 'older')]"),
                Condition.visible)
               .click();
        browser.findElementInAllFrames(By.xpath("//*[contains(@class, 'fd-dialog')]//input[@type='text']"), Condition.visible)
               .setValue(EXISTING_FOLDER);
        browser.findElementInAllFrames(By.xpath("//button[normalize-space(.)='OK']"), Condition.visible)
               .click();

        browser.findElementInAllFrames(By.xpath("//*[text()[contains(., 'An item named " + EXISTING_FOLDER + " already exists')]]"),
                Condition.visible);
    }

    /**
     * An item deleted behind the view's back: acting on it answers with a sentence naming it - not a
     * status phrase - and the view drops the stale row.
     */
    @Test
    void anItemDeletedBehindTheViewsBackIsReportedAndDisappears() {
        restAssuredExecutor.execute(() -> given().multiPart("file", GONE_FILE, "content".getBytes(StandardCharsets.UTF_8), "text/plain")
                                                 .when()
                                                 .post(BASE + "?path=/")
                                                 .then()
                                                 .statusCode(200));

        ide.openIde();
        browser.clickOnElementById("perspective-documentStorage");
        By rowMenu = By.xpath("//tr[contains(normalize-space(.), '" + GONE_FILE + "')]//button[contains(@aria-label, 'context menu')]");
        browser.findElementInAllFrames(rowMenu, Condition.visible);

        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("[\"/" + GONE_FILE + "\"]")
                                                 .when()
                                                 .delete(BASE)
                                                 .then()
                                                 .statusCode(204));

        browser.findElementInAllFrames(rowMenu, Condition.visible)
               .click();
        browser.findElementInAllFrames(By.xpath("//li[.//*[normalize-space(text())='Delete'] or @title='Delete']"), Condition.visible)
               .click();
        browser.findElementInAllFrames(By.xpath("//button[normalize-space(.)='Delete']"), Condition.visible)
               .click();

        browser.findElementInAllFrames(By.xpath("//*[text()[contains(., '" + GONE_FILE + " no longer exists')]]"), Condition.visible);
        long deadline = System.currentTimeMillis() + TIMEOUT.toMillis();
        while (browser.findOptionalElementInAllFrames(rowMenu, 1, Condition.visible)
                      .isPresent()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("the row of the deleted item is still listed");
            }
        }
    }

}
