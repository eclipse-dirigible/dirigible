/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 */
package pagesit;

import java.util.List;

import org.eclipse.dirigible.sdk.component.Component;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;
import org.eclipse.dirigible.sdk.pages.SitemapContributor;
import org.eclipse.dirigible.sdk.pages.SitemapEntry;

/** The product list in the language its address names. */
@Component
public class LocalizedProductsPage implements PageHandler, SitemapContributor {

    private final Catalog catalog;

    public LocalizedProductsPage(Catalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public String path() {
        return "/{language}/products";
    }

    @Override
    public PageResult render(PageRequest request) {
        return ProductsPage.listOf(catalog);
    }

    /** A route with a variable is listed by what its handler names: here the one translated language. */
    @Override
    public List<SitemapEntry> sitemapEntries() {
        return List.of(SitemapEntry.of("/bg/products"));
    }
}
