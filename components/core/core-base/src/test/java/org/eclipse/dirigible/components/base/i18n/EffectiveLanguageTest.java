/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.i18n;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The order every layer reads a language in (#9162): none on purpose, else the bound language, else
 * the request's - negotiated against the offered languages (#9376) - else none, or for
 * {@code current()} the installation's default.
 */
class EffectiveLanguageTest {

    @BeforeEach
    void offer() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
    }

    @AfterEach
    void restore() {
        ThreadLanguage.clear();
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }

    @Test
    void a_preferred_language_that_is_not_offered_gives_way_to_an_offered_one() {
        assertThat(EffectiveLanguage.find(request("de-DE,de;q=0.9,bg;q=0.8"))).contains("bg");
    }

    @Test
    void a_range_with_no_weight_is_not_acceptable() {
        assertThat(EffectiveLanguage.find(request("bg;q=0,en"))).contains("en");
    }

    @Test
    void a_header_naming_no_offered_language_names_none() {
        assertThat(EffectiveLanguage.find(request("de"))).isEmpty();
        assertThat(EffectiveLanguage.current(request("de"))).isEqualTo("en");
    }

    @Test
    void a_language_is_read_however_it_is_spelled_and_answered_in_the_offered_form() {
        assertThat(EffectiveLanguage.find(request("bg_BG"))).contains("bg");
        assertThat(EffectiveLanguage.find(request("en-US"))).contains("en");
    }

    @Test
    void any_language_names_none() {
        assertThat(EffectiveLanguage.find(request("*"))).isEmpty();
    }

    @Test
    void a_malformed_header_names_none() {
        assertThat(EffectiveLanguage.find(request("bg;q=nonsense"))).isEmpty();
    }

    @Test
    void an_offered_language_is_answered_in_the_offered_form() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en-US,bg_BG");

        assertThat(EffectiveLanguage.find(request("bg"))).contains("bg-BG");
    }

    @Test
    void the_bound_language_wins_over_the_request() {
        try (ThreadLanguage.Scope scope = ThreadLanguage.bind("bg")) {
            assertThat(EffectiveLanguage.find(request("en"))).contains("bg");
        }
    }

    @Test
    void an_unreadable_bound_language_falls_through_to_the_request() {
        try (ThreadLanguage.Scope scope = ThreadLanguage.bind("*")) {
            assertThat(EffectiveLanguage.find(request("bg"))).contains("bg");
        }
    }

    @Test
    void a_thread_bound_to_no_language_has_none_whatever_the_request_says() {
        try (ThreadLanguage.Scope scope = ThreadLanguage.bindNone()) {
            assertThat(EffectiveLanguage.find(request("bg"))).isEmpty();
            assertThat(EffectiveLanguage.current(request("bg"))).isEqualTo("en");
        }
    }

    @Test
    void with_nothing_known_current_is_the_default_language() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en");

        assertThat(EffectiveLanguage.find(null)).isEmpty();
        assertThat(EffectiveLanguage.current(null)).isEqualTo("bg");
        assertThat(EffectiveLanguage.current(request(null))).isEqualTo("bg");
    }

    @Test
    void between_offered_languages_of_one_subtag_the_administrators_order_decides() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en-US,en-GB");
        assertThat(EffectiveLanguage.find(request("en"))).contains("en-US");

        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en-GB,en-US");
        assertThat(EffectiveLanguage.find(request("en"))).contains("en-GB");
    }

    @Test
    void the_negotiation_is_kept_on_the_request_while_its_header_and_the_offered_languages_hold() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(RequestLanguage.HEADER, "de,bg;q=0.8");

        assertThat(EffectiveLanguage.find(request)).contains("bg");
        assertThat(EffectiveLanguage.find(request)).contains("bg");

        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,de");
        assertThat(EffectiveLanguage.find(request)).contains("de");
    }

    private static HttpServletRequest request(String acceptLanguage) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader(RequestLanguage.HEADER)).thenReturn(acceptLanguage);
        return request;
    }
}
