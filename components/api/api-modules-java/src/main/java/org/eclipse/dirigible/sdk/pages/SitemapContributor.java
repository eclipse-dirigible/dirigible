/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.pages;

import java.util.List;

/**
 * Implemented by a {@link PageHandler} that decides its own entries of the site's
 * {@code sitemap.xml}. A page whose route has no variable is listed by itself; a page whose route
 * has one ({@code /product/{slug}}) cannot be, because only the application knows which products
 * exist - it lists them here. An empty list keeps the page out of the sitemap.
 */
public interface SitemapContributor {

    /**
     * The addresses of this page to list.
     *
     * @return the entries, never {@code null}
     */
    List<SitemapEntry> sitemapEntries();
}
