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

import java.util.Locale;
import java.util.Map;

/**
 * What one render knows beyond the page's own data: the page it renders, the locale its numbers and
 * dates are formatted in, and how its helpers build links and read texts.
 *
 * @param page the page being rendered, read by page files as {@code page}
 * @param locale the locale of the page's language
 * @param links how a link is built
 * @param messages how a translated text is read
 */
public record RenderContext(PageInfo page, Locale locale, Links links, Messages messages) {

    /** Builds the addresses a page file writes. */
    public interface Links {

        /**
         * The link to a page of the site.
         *
         * @param path the page's path relative to the site, starting with {@code /}
         * @return the link, as it is written into an {@code href}
         */
        String page(String path);

        /**
         * The link to a static file of the project.
         *
         * @param path the file's path relative to the project
         * @return the link, as it is written into an {@code href} or a {@code src}
         */
        String asset(String path);

        /**
         * The link to a public file of the tenant's document store, under a folder the project declares
         * public.
         *
         * @param path the file's path in the document store
         * @return the link, as it is written into an {@code href} or a {@code src}
         */
        String file(String path);

        /**
         * The absolute form of a link, for the places that need one: a canonical address, a social preview,
         * structured data.
         *
         * @param link a link starting with {@code /}, or one that is absolute already
         * @return the link with the site's origin
         */
        String absolute(String link);
    }

    /** Reads the texts of a page in the page's language. */
    @FunctionalInterface
    public interface Messages {

        /**
         * A text of a message catalog.
         *
         * @param key the catalog key, {@code <project>:<path>}
         * @param fallback the text in the default language, used when no catalog carries the key
         * @param parameters the values of the text's placeholders
         * @return the text
         */
        String text(String key, String fallback, Map<String, Object> parameters);
    }
}
