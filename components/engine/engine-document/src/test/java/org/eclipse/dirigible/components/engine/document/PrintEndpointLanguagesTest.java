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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.web.server.ResponseStatusException;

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
        // Bulgarian is offered: a request for a language the installation does not offer names none
        // (#9376).
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");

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
    void withoutLangAPrintIsInTheRequestLanguage() throws Exception {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en");

        assertThrows(ResponseStatusException.class, () -> print(request("en-US")));
        verify(catalog).resolve("GoodsReceipt", "en", null);
    }

    @Test
    void withoutLangAndUiLanguageAPrintIsInTheDefaultLanguage() throws Exception {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg-BG,en");

        assertThrows(ResponseStatusException.class, () -> print(request(null)));
        verify(catalog).resolve("GoodsReceipt", "bg", null);
    }

    /** Prints without {@code lang}; the catalog stops the print once it is asked for the template. */
    private void print(HttpServletRequest request) throws Exception {
        when(catalog.resolve(any(), any(), any())).thenThrow(new IOException("stop"));
        endpoint.print("GoodsReceipt", null, null, "{}", request);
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
