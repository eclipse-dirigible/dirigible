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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.browser.HtmlElementType;
import org.eclipse.dirigible.tests.framework.ide.Workbench;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

/**
 * Publish all keeps an unlocked Preview on its page (#9382). It announces the workspace itself, and
 * the Preview took every announced path for a file: the workspace's empty rest became
 * {@code /services/web}, which answers "Access Denied".
 */
class PreviewPublishAllIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "preview-publish-all-it";
    private static final String PAGE = "/services/web/" + PROJECT + "/index.html";

    /** The URL of the page the Preview view shows, looked for through the nested view frames. */
    private static final String PREVIEW_URL = "const find = (win) => {" //
            + "  for (const frame of win.document.querySelectorAll('iframe')) {" //
            + "    const inner = frame.contentWindow;" //
            + "    if (inner.location.pathname.endsWith('/view-preview/preview.html')) return inner;" //
            + "    const found = find(inner);" //
            + "    if (found) return found;" //
            + "  }" //
            + "  return null;" //
            + "};" //
            + "const preview = find(window);" //
            + "return preview ? preview.document.getElementById('preview-iframe').contentWindow.location.href : null;";

    @Autowired
    private IRepository repository;

    @Test
    void publishAllReloadsAnUnlockedPreviewInsteadOfLeavingIt() {
        repository.createResource(IRepositoryStructure.PATH_USERS + "/admin/workspace/" + PROJECT + "/index.html",
                "<h1>Preview</h1>".getBytes(StandardCharsets.UTF_8));
        Workbench workbench = ide.openWorkbench();
        workbench.publishAll(false);

        ide.getBrowser()
           .clickOnElementWithText(HtmlElementType.ANCHOR, "Preview");
        workbench.openFile(PROJECT, "index.html");
        awaitPreviewOn(PAGE, "the selected file is previewed");

        workbench.clickPublishAll();
        ide.assertPublishedAllProjectsMessage();
        // The Preview acts on the announcement at once; give a wrong navigation the time to land.
        Selenide.sleep(3000);
        awaitPreviewOn(PAGE, "Publish all leaves the Preview on its page");
    }

    private static void awaitPreviewOn(String page, String what) {
        // Selenide's driver is bound to the test thread, so Awaitility must poll on it.
        await().pollInSameThread()
               .atMost(Duration.ofSeconds(30))
               .untilAsserted(() -> {
                   Selenide.switchTo()
                           .defaultContent();
                   String url = Selenide.executeJavaScript(PREVIEW_URL);
                   assertTrue(url != null && url.endsWith(page), what + ": expected " + page + ", the Preview shows " + url);
               });
    }
}
