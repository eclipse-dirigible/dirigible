/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PageLanguagesTest {

    @BeforeEach
    void configureLanguages() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg-BG,de");
    }

    @AfterEach
    void restoreLanguages() {
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }

    @Test
    void aPageWhoseRouteNamesNoLanguageIsInTheDefaultOne() {
        assertEquals(Optional.of("en"), PageLanguages.of(Map.of()));
        assertEquals(Optional.of("en"), PageLanguages.of(Map.of("slug", "bg")));
    }

    @Test
    void aRouteVariableSelectsALanguageByItsTagOrItsCode() {
        assertEquals(Optional.of("bg-BG"), PageLanguages.of(Map.of("language", "bg-BG")));
        assertEquals(Optional.of("bg-BG"), PageLanguages.of(Map.of("language", "bg")));
        assertEquals(Optional.of("de"), PageLanguages.of(Map.of("language", "de")));
        assertEquals(Optional.of("en"), PageLanguages.of(Map.of("language", "en")));
    }

    @Test
    void aLanguageTheApplicationDoesNotHaveIsNoPage() {
        assertEquals(Optional.empty(), PageLanguages.of(Map.of("language", "fr")));
        assertEquals(Optional.empty(), PageLanguages.of(Map.of("language", "")));
    }

    @Test
    void aLanguageAnswersAtOneSpellingOnly() {
        assertEquals(Optional.empty(), PageLanguages.of(Map.of("language", "BG")));
        assertEquals(Optional.empty(), PageLanguages.of(Map.of("language", "bg_BG")));
        assertEquals(Optional.empty(), PageLanguages.of(Map.of("language", "bg-bg")));
    }
}
