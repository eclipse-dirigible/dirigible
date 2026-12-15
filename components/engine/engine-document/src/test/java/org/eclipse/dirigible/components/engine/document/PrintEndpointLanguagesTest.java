/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.document;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The print dialog's template languages are named in the caller's UI language (#8877), and without
 * one in the installation's default language, which is also the template language a call without
 * {@code lang} prints in (#9373).
 */
class PrintEndpointLanguagesTest {

    private final PrintTemplateCatalog catalog = mock(PrintTemplateCatalog.class);

    private final PrintEndpoint endpoint = new PrintEndpoint(catalog, mock(PrintImageResolver.class));

    @AfterEach
    void restoreLanguages() {
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }

    @Test
    void aBulgarianUiNamesTheLanguagesInBulgarian() throws Exception {
        assertEquals(List.of("Български", "Английски", "xx"), names(request("bg-BG")));
    }

    @Test
    void anEnglishUiNamesTheLanguagesInEnglish() throws Exception {
        assertEquals(List.of("Bulgarian", "English", "xx"), names(request("en-US")));
    }

    @Test
    void withoutAUiLanguageTheLanguagesAreNamedInTheDefaultLanguage() throws Exception {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en");

        assertEquals(List.of("Български", "Английски", "xx"), names(request(null)));
    }

    @Test
    void withoutLangTheTemplateLanguageIsTheRequestOne() throws Exception {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en");

        endpoint.listTemplates("GoodsReceipt", null, false, request("en-US"));
        verify(catalog).list("GoodsReceipt", "en", false);
    }

    @Test
    void withoutLangAndUiLanguageTheTemplateLanguageIsTheDefaultOne() throws Exception {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg-BG,en");

        endpoint.listTemplates("GoodsReceipt", null, false, request(null));
        verify(catalog).list("GoodsReceipt", "bg", false);
    }

    private List<String> names(HttpServletRequest request) throws Exception {
        when(catalog.languages("GoodsReceipt")).thenReturn(List.of("bg", "en", "xx"));

        return endpoint.getLanguages("GoodsReceipt", request)
                       .getBody()
                       .stream()
                       .map(language -> language.get("name"))
                       .toList();
    }

    private static HttpServletRequest request(String acceptLanguage) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Accept-Language")).thenReturn(acceptLanguage);
        return request;
    }
}
