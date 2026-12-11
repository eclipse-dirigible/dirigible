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
import java.util.Map;

import org.eclipse.dirigible.sdk.component.Component;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;
import org.eclipse.dirigible.sdk.security.User;

/** The product list in the default language. */
@Component
public class ProductsPage implements PageHandler {

    private final Catalog catalog;

    public ProductsPage(Catalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public String path() {
        return "/products";
    }

    @Override
    public PageResult render(PageRequest request) {
        return listOf(catalog);
    }

    /** The product list with its structured data and the language the platform has bound for the page. */
    static PageResult listOf(Catalog catalog) {
        Map<String, Object> itemList = new LinkedHashMap<>();
        itemList.put("@context", "https://schema.org");
        itemList.put("@type", "ItemList");
        itemList.put("itemListElement", catalog.all()
                                               .stream()
                                               .map(Product::name)
                                               .toList());
        return PageResult.view("pages/products.ssr.html")
                         .with("products", catalog.all())
                         .with("itemList", itemList)
                         .with("boundLanguage", User.findLanguage()
                                                    .orElse("none"));
    }
}
