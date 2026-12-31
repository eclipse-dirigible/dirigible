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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.tests.base.KeycloakUserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.WebDriverConditions;

/**
 * #9154: the tenant picker speaks the language of the instance - its first language on a first
 * visit, else the one the user chose in a shell's Settings. It used to be English only, and could
 * not load the translator at all: before a tenant is chosen the tenant selection filter let through
 * neither of its two scripts.
 */
class KeycloakTenantPickerLanguageIT extends KeycloakUserInterfaceIntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(60);

    /** A tenant the person's groups name, which this instance has never been told about. */
    private static final String UNKNOWN_TENANT = "not-here-9154";

    @Test
    void thePickerSpeaksTheInstancesLanguageAndTheOneTheUserChose() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en");
        DirigibleTestTenant warehouse = provisionTenant("Warehouse");
        DirigibleTestTenant office = provisionTenant("Office");
        String email = "owner.language@example.com";
        grant(email, warehouse, "Owner");
        grant(email, office, "Owner");
        String unknownGroup = UNKNOWN_TENANT + "." + APP_ID + ".Owner";
        KEYCLOAK.ensureGroup(unknownGroup);
        KEYCLOAK.addUserToGroup(email, unknownGroup);

        signInAndOpen("/services/web/application/index.html", email);
        Selenide.webdriver()
                .shouldHave(WebDriverConditions.urlContaining("/tenant-selection.html"), WAIT);

        // a first visit, nothing chosen: the instance's first language
        Selenide.$("h1")
                .shouldHave(Condition.exactText("Изберете наемател"), WAIT);
        assertEquals("bg", Selenide.executeJavaScript("return document.documentElement.lang;"));
        Selenide.$(".tenant-tile[data-tenant='" + UNKNOWN_TENANT + "']")
                .shouldHave(Condition.text("Не е наличен. Свържете се с администратора."), WAIT);

        // a refusal from the server, in the same language: a tenant the person does not hold
        Selenide.executeJavaScript(
                "Alpine.$data(document.body).select({ id: 'not-mine-9154', name: 'Other', provisionedHere: true, state: 'READY' });");
        Selenide.$(By.cssSelector("[role='alert']"))
                .shouldHave(Condition.exactText("Вече не сте член на този наемател."), WAIT);

        // the language the user chose in a shell's Settings wins over the instance's first one
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");
        Selenide.refresh();
        Selenide.$("h1")
                .shouldHave(Condition.exactText("Изберете наемател"), WAIT);

        // and with nothing chosen on that instance, its first language - English - is back
        Selenide.executeJavaScript("localStorage.removeItem('codbex.harmonia.language');");
        Selenide.refresh();
        Selenide.$("h1")
                .shouldHave(Condition.exactText("Select a tenant"), WAIT);
    }

    @AfterEach
    void resetLanguage() {
        Selenide.executeJavaScript("localStorage.removeItem('codbex.harmonia.language');");
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }
}
