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

import java.nio.charset.StandardCharsets;

import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.browser.HtmlAttribute;
import org.eclipse.dirigible.tests.framework.browser.HtmlElementType;
import org.eclipse.dirigible.tests.framework.ide.Workbench;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;

/**
 * The form builder's Code tab hosts the embeddable Monaco editor. Monaco is delivered
 * asynchronously by the AMD loader, so a directive that touched the {@code monaco} global while
 * linking left the tab empty on any opening that lost the race (#9407). This opens a form, switches
 * to the Code tab and asserts the editor is rendered with the form's own code.
 */
public class FormBuilderCodeTabIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "FormBuilderCodeTabIT";
    private static final String FORM_FILE = "sample.form";
    private static final String FORM_CODE_MARKER = "formCodeMarker9407";
    private static final String FORM_JSON = "{\"metadata\":{},\"feeds\":[],\"scripts\":[],\"code\":\"$scope.marker = '" + FORM_CODE_MARKER
            + "';\",\"form\":{\"id\":\"sample\",\"name\":\"sample\",\"title\":\"sample\",\"items\":[]},\"styles\":[]}";

    @Autowired
    private IRepository repository;

    @Test
    void codeTab_shows_the_editor_with_the_forms_code() {
        repository.createResource(IRepositoryStructure.PATH_USERS + "/admin/workspace/" + PROJECT + "/" + FORM_FILE,
                FORM_JSON.getBytes(StandardCharsets.UTF_8));

        Workbench workbench = ide.openWorkbench();
        workbench.openFile(PROJECT, FORM_FILE);
        browser.assertElementExistByAttributePatternAndText(HtmlElementType.SPAN, HtmlAttribute.CLASS, "fd-icon-tab-bar__tag", FORM_FILE);

        browser.findElementInAllFrames(By.xpath("//*[contains(@class,'fd-icon-tab-bar__tag') and normalize-space(.)='Code']"),
                Condition.visible);
        Selenide.$(By.xpath("//*[contains(@class,'fd-icon-tab-bar__tag') and normalize-space(.)='Code']"))
                .click();

        Selenide.$(By.cssSelector("code-editor .monaco-editor, .fb-panel .monaco-editor"))
                .shouldBe(Condition.visible);
        Selenide.$(By.xpath("//*[contains(@class,'view-lines')]//*[contains(text(),'" + FORM_CODE_MARKER + "')]"))
                .shouldBe(Condition.visible);
    }
}
