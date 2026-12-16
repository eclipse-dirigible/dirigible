/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.commons.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.Test;

/**
 * One language however it is spelled, and one rule by which it finds a locale or a catalog folder
 * (#9162).
 */
public class AppLanguageTest {

    @Test
    public void readsEveryFormOfALanguage() {
        for (String form : List.of("bg", "BG", " bg ")) {
            assertEquals(form, "bg", AppLanguage.of(form)
                                                .orElseThrow()
                                                .locale());
        }
        for (String form : List.of("bg-BG", "bg_BG", "bg-bg", "BG_bg")) {
            AppLanguage language = AppLanguage.of(form)
                                              .orElseThrow();
            assertEquals(form, "bg-BG", language.locale());
            assertEquals(form, "bg", language.code());
        }
    }

    @Test
    public void aBlankAWildcardOrAnUnreadableValueIsNoLanguage() {
        for (String value : new String[] {null, "", "  ", "*", "!!", "-"}) {
            assertEquals(String.valueOf(value), Optional.empty(), AppLanguage.of(value));
        }
    }

    @Test
    public void aLanguageMatchesItsOtherSpellingsBothWays() {
        AppLanguage bulgarian = AppLanguage.of("bg-BG")
                                           .orElseThrow();
        assertTrue(bulgarian.matches("bg"));
        assertTrue(bulgarian.matches("BG"));
        assertTrue(bulgarian.matches("bg_bg"));
        assertTrue(AppLanguage.of("bg")
                              .orElseThrow()
                              .matches("bg-BG"));
        assertFalse(bulgarian.matches("en"));
        assertFalse(bulgarian.matches(null));
    }

    @Test
    public void theExactCandidateWinsElseTheFirstByPrimarySubtag() {
        assertEquals(Optional.of("bg-BG"), AppLanguage.pick(List.of("bg", "bg-BG", "en"), "bg_bg"));
        assertEquals(Optional.of("bg"), AppLanguage.pick(List.of("bg-BG", "bg"), "BG"));
        assertEquals("a locale finds a plain-code folder", Optional.of("bg"), AppLanguage.pick(List.of("en-US", "bg"), "bg-BG"));
        assertEquals("a code finds a locale folder", Optional.of("bg-BG"), AppLanguage.pick(List.of("en-US", "bg-BG"), "bg"));
        assertEquals("the first alphabetically", Optional.of("bg-AA"), AppLanguage.pick(List.of("bg-ZZ", "bg-AA"), "bg"));
        assertEquals(Optional.empty(), AppLanguage.pick(List.of("en-US", "de"), "bg"));
        assertEquals(Optional.empty(), AppLanguage.pick(List.of("bg"), "*"));
    }

    @Test
    public void inOrderTheExactCandidateWinsElseTheFirstInTheGivenOrder() {
        assertEquals("the administrator's order, not the alphabet", Optional.of("en-US"),
                AppLanguage.pickInOrder(List.of("en-US", "en-GB"), "en"));
        assertEquals(Optional.of("en-GB"), AppLanguage.pickInOrder(List.of("en-GB", "en-US"), "en"));
        assertEquals("the exact one still wins", Optional.of("en-GB"), AppLanguage.pickInOrder(List.of("en-US", "en-GB"), "en_gb"));
        assertEquals(Optional.empty(), AppLanguage.pickInOrder(List.of("en-US", "de"), "bg"));
        assertEquals(Optional.empty(), AppLanguage.pickInOrder(List.of("bg"), "*"));
    }
}
