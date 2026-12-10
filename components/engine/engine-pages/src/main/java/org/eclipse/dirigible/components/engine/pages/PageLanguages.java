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

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.commons.config.AppLanguage;
import org.eclipse.dirigible.commons.config.ApplicationLanguages;

/**
 * The one rule for the language of a page: it is part of the address, never of the visitor. A page
 * is in the application's default language, unless its route has a {@value #VARIABLE} variable,
 * which then names one of the application's languages.
 *
 * <p>
 * The {@code Accept-Language} header is deliberately not read. A search engine indexes an address,
 * and an address that answers in the language of whoever asks is indexed in the crawler's language
 * and no other.
 */
final class PageLanguages {

    /** The route variable that selects the language of a page. */
    static final String VARIABLE = "language";

    private PageLanguages() {}

    /**
     * The language of the page a request asks for.
     *
     * @param pathVariables the values of the route's variables
     * @return the language as the application configures it, or empty when the address names a language
     *         the application does not have - there is no such page then
     */
    static Optional<String> of(Map<String, String> pathVariables) {
        List<String> languages = ApplicationLanguages.get();
        String requested = pathVariables.get(VARIABLE);
        if (requested == null) {
            return Optional.of(languages.getFirst());
        }
        // Exact, case included: one language must not answer at addresses that differ only in case.
        return languages.stream()
                        .filter(language -> requested.equals(language) || AppLanguage.of(language)
                                                                                     .map(AppLanguage::code)
                                                                                     .filter(requested::equals)
                                                                                     .isPresent())
                        .findFirst();
    }
}
