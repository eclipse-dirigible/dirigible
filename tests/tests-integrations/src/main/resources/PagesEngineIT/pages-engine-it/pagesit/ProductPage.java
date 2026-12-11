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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.sdk.component.Component;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;
import org.eclipse.dirigible.sdk.pages.SitemapContributor;
import org.eclipse.dirigible.sdk.pages.SitemapEntry;

/** One product. Only the catalogue knows which products exist, so the page lists them for the sitemap. */
@Component
public class ProductPage implements PageHandler, SitemapContributor {

    private final Catalog catalog;

    public ProductPage(Catalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public String path() {
        return "/product/{slug}";
    }

    @Override
    public PageResult render(PageRequest request) {
        return catalog.findBySlug(request.pathParam("slug"))
                      .map(product -> PageResult.view("pages/product.ssr.html")
                                                .with("product", product)
                                                .with("structuredData", structuredDataOf(product)))
                      .orElseGet(PageResult::notFound);
    }

    @Override
    public List<SitemapEntry> sitemapEntries() {
        return catalog.all()
                      .stream()
                      .map(product -> new SitemapEntry("/product/" + product.slug(), product.updated()))
                      .toList();
    }

    private static Map<String, Object> structuredDataOf(Product product) {
        Map<String, Object> offer = new LinkedHashMap<>();
        offer.put("@type", "Offer");
        offer.put("price", product.price());
        offer.put("priceCurrency", product.currency());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("@context", "https://schema.org");
        data.put("@type", "Product");
        data.put("name", product.name());
        data.put("description", product.summary());
        data.put("dateModified", product.updated());
        data.put("offers", offer);
        return data;
    }
}
