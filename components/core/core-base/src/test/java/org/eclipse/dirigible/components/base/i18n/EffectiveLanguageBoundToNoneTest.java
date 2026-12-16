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

import jakarta.servlet.http.HttpServletRequest;

/**
 * Work bound to no language reads none, whatever its request asks for (#9159): an export's rows are
 * read under it, so the file holds the base values whoever downloads it.
 */
class EffectiveLanguageBoundToNoneTest {

    @BeforeEach
    void offer() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
    }

    @AfterEach
    void clear() {
        ThreadLanguage.clear();
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }

    @Test
    void a_request_language_applies_outside_the_binding_and_not_inside_it() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader(RequestLanguage.HEADER)).thenReturn("bg-BG,bg;q=0.9");

        assertThat(EffectiveLanguage.find(request)).isPresent();
        try (ThreadLanguage.Scope scope = ThreadLanguage.bindNone()) {
            assertThat(EffectiveLanguage.find(request)).isEmpty();
        }
        assertThat(EffectiveLanguage.find(request)).isPresent();
    }
}
