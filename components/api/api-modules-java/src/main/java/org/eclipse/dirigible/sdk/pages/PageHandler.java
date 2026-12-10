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

/**
 * Self-describing contract for a server-rendered page. A
 * {@link org.eclipse.dirigible.sdk.component.Component @Component} bean that implements this
 * interface IS a page of its project's site: it names the route it answers through {@link #path()}
 * and supplies the data of one request through {@link #render(PageRequest)}. The page is served,
 * without a signed-in user, at {@code /public/pages/<project><path>}.
 *
 * <p>
 * The data is filled into the page on the server, so the response is complete HTML a crawler can
 * index; in the browser the page's own scripts only enhance that markup.
 *
 * <p>
 * Example:
 *
 * <pre>
 * {@literal @}Component
 * public class ProductPage implements PageHandler {
 *
 *     private final Catalog catalog;
 *
 *     public ProductPage(Catalog catalog) { this.catalog = catalog; }
 *
 *     public String path() { return "/product/{slug}"; }
 *
 *     public PageResult render(PageRequest request) {
 *         return catalog.findBySlug(request.pathParam("slug"))
 *                       .map(product -&gt; PageResult.view("pages/product.ssr.html").with("product", product))
 *                       .orElseGet(PageResult::notFound);
 *     }
 * }
 * </pre>
 */
public interface PageHandler {

    /**
     * The route this page answers, relative to the site of its project: a path starting with {@code /}
     * whose segments are literals or variables in braces, e.g. {@code "/"}, {@code "/products"},
     * {@code "/product/{slug}"}. A literal segment wins over a variable one. A variable named
     * {@code language} selects the language of the page and must name one of the application's
     * languages.
     *
     * @return the route
     */
    String path();

    /**
     * Answers one request: the page to render with its data, or that there is no such page, or where it
     * moved.
     *
     * @param request the request
     * @return the result, never {@code null}
     */
    PageResult render(PageRequest request);
}
