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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.Predicate;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;

import com.codeborne.selenide.Selenide;

/**
 * #9153: Home speaks the language the user chose in a shell's Settings - or, with nothing chosen,
 * the instance's first language - and every shell names the other shells in that language. Home
 * used to load no translator and the switchers showed each {@code shell.json} label as is, so both
 * were English whatever the user picked.
 *
 * <p>
 * This needs a real browser: the texts are rendered by Alpine through the i18n runtime, in the
 * language the locale store settles on.
 */
// One Dirigible boot for the whole class: the methods only read, and each resets what it sets.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class HomeLanguageHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String HOME = "/services/web/home/index.html";

    private static final String MONITORING = "/services/web/monitoring/index.html";

    /** Home's texts once its catalogs and destinations are loaded, or {@code pending}. */
    private static final String HOME_TEXTS =
            """
                    if (!window.Alpine || !Alpine.store('shells') || !Alpine.store('shells').loaded
                        || !Alpine.store('i18n') || !Alpine.store('i18n').ready) return 'pending';
                    var text = function (selector) { var e = document.querySelector(selector); return e ? e.textContent.trim() : ''; };
                    var cards = Array.prototype.map.call(document.querySelectorAll('a.home-tile'), function (a) { return a.textContent.replace(/\\s+/g, ' ').trim(); });
                    return [document.documentElement.lang, text('h1'), text('h1 + p'),
                        document.getElementById('home-theme-trigger').getAttribute('aria-label'), text('#home-logout')].concat(cards).join(' | ');
                    """;

    /** The names the switcher lists once its catalogs are loaded, or {@code pending}. */
    private static final String SWITCHER = """
            if (!window.Alpine || !Alpine.store('shells') || !Alpine.store('shells').loaded
                || !Alpine.store('i18n') || !Alpine.store('i18n').ready) return 'pending';
            var shells = Alpine.store('shells');
            var names = shells.items.map(function (shell) { return shells.labelFor(shell); }).sort();
            var rendered = Array.prototype.filter.call(document.querySelectorAll('li[x-h-menu-item] span'), function (span) {
              return names.indexOf(span.textContent.trim()) >= 0;
            }).length;
            return names.join(', ') + ' | rendered ' + rendered + ' | '
                + shells.labelFor({ id: 'thirdPartyShell', label: 'Third party' });
            """;

    /** The Applications card as Home renders it in Bulgarian: its name and its description. */
    private static final String APPLICATIONS_CARD = "Приложения Всички бизнес приложения в едно работно пространство.";

    @Test
    void home_follows_the_language_the_user_chose() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        ide.openPath(HOME);
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");
        Selenide.refresh();

        assertBulgarianHome();
    }

    @Test
    void home_speaks_the_instances_first_language_when_nothing_is_chosen() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en");
        ide.openPath(HOME);
        Selenide.executeJavaScript("localStorage.removeItem('codbex.harmonia.language');");
        Selenide.refresh();

        assertBulgarianHome();
    }

    @Test
    void a_shell_names_the_other_shells_in_the_users_language() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        ide.openPath(MONITORING);
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");
        Selenide.refresh();

        String switcher = poll(SWITCHER, value -> value.contains("Приложения"));
        List<String> parts = List.of(switcher.split(" \\| "));
        // every listed shell by its Bulgarian name, none by its English label
        assertEquals("Администрация, База данни, Конструктор, Лично, Партньор, Приложения, Разработка", parts.get(0), switcher);
        assertEquals("rendered 7", parts.get(1), "the switcher renders the names the store gives: " + switcher);
        // a shell registered without a catalog key keeps its own label
        assertEquals("Third party", parts.get(2), switcher);
    }

    private void assertBulgarianHome() {
        String texts = poll(HOME_TEXTS, value -> value.contains(APPLICATIONS_CARD));
        List<String> parts = List.of(texts.split(" \\| "));
        assertEquals("bg", parts.get(0), "<html lang>: " + texts);
        assertEquals("Добре дошли, admin", parts.get(1), texts);
        assertEquals("Всичко започва оттук. Изберете къде искате да работите днес.", parts.get(2), texts);
        assertEquals("Тема", parts.get(3), texts);
        assertEquals("Изход", parts.get(4), texts);
        assertTrue(parts.subList(5, parts.size())
                        .contains(APPLICATIONS_CARD),
                "the Applications card: " + texts);
        String greeting = Selenide.executeJavaScript("return document.querySelector('h1').previousElementSibling.textContent.trim();");
        assertTrue(List.of("Добре дошли отново", "Добро утро", "Добър ден", "Добър вечер")
                       .contains(greeting),
                "the greeting: " + greeting);
    }

    private static String poll(String script, Predicate<String> done) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(script);
            if (value != null && done.test(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
    }

    @AfterEach
    void cleanup() {
        Selenide.executeJavaScript("localStorage.removeItem('codbex.harmonia.language');");
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }
}
