/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import java.util.List;

/**
 * What a page file reads about the page it renders, under the reserved name {@code page}.
 *
 * @param path the requested path relative to the site, e.g. {@code /product/blue-shirt}
 * @param canonical the absolute address a search engine should index the page under
 * @param language the language of the page, e.g. {@code en} or {@code bg-BG}
 * @param languages the languages of the application, the default one first
 * @param indexable whether a search engine may index the page
 * @param status the HTTP status the page is answered with
 */
public record PageInfo(String path, String canonical, String language, List<String> languages, boolean indexable, int status) {

    /**
     * Creates the description of a page.
     *
     * @param path the requested path relative to the site
     * @param canonical the absolute address to index the page under
     * @param language the language of the page
     * @param languages the languages of the application
     * @param indexable whether a search engine may index the page
     * @param status the HTTP status the page is answered with
     */
    public PageInfo {
        languages = List.copyOf(languages);
    }
}
