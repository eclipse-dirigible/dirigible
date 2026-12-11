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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPatternParser;

class PageRoutesTest {

    private static final PageHandler HANDLER = new PageHandler() {

        @Override
        public String path() {
            return "/";
        }

        @Override
        public PageResult render(PageRequest request) {
            return PageResult.notFound();
        }
    };

    private final PageRoutes routes = new PageRoutes();

    private static PageRoute route(String project, String fqn, String pattern) {
        return new PageRoute(project, fqn, PathPatternParser.defaultInstance.parse(pattern), HANDLER,
                PageRoutesTest.class.getClassLoader());
    }

    private Optional<PageRoutes.Match> match(String project, String path) {
        return routes.match(project, PathContainer.parsePath(path));
    }

    @Test
    void aPathIsAnsweredByThePageWhoseRouteItMatches() {
        routes.register(route("shop", "shop.HomePage", "/"));
        routes.register(route("shop", "shop.ProductPage", "/product/{slug}"));

        assertEquals("shop.HomePage", match("shop", "/").orElseThrow()
                                                        .route()
                                                        .fqn());
        PageRoutes.Match product = match("shop", "/product/blue-shirt").orElseThrow();
        assertEquals("shop.ProductPage", product.route()
                                                .fqn());
        assertEquals(Map.of("slug", "blue-shirt"), product.variables());
        assertTrue(match("shop", "/nothing").isEmpty());
    }

    @Test
    void aLiteralRouteWinsOverAVariableOneWhateverTheOrderOfRegistration() {
        routes.register(route("shop", "shop.AnyPage", "/{*rest}"));
        routes.register(route("shop", "shop.ProductPage", "/product/{slug}"));
        routes.register(route("shop", "shop.NewProductPage", "/product/new"));

        assertEquals("shop.NewProductPage", match("shop", "/product/new").orElseThrow()
                                                                         .route()
                                                                         .fqn());
        assertEquals("shop.ProductPage", match("shop", "/product/old").orElseThrow()
                                                                      .route()
                                                                      .fqn());
        assertEquals("shop.AnyPage", match("shop", "/about/us").orElseThrow()
                                                               .route()
                                                               .fqn());
    }

    @Test
    void aVariableIsHandedOverDecoded() {
        routes.register(route("shop", "shop.ProductPage", "/product/{slug}"));

        assertEquals(Map.of("slug", "50% off & more"), match("shop", "/product/50%25%20off%20%26%20more").orElseThrow()
                                                                                                         .variables());
    }

    @Test
    void aPathWithATrailingSlashIsAnotherPath() {
        routes.register(route("shop", "shop.ProductsPage", "/products"));

        assertTrue(match("shop", "/products").isPresent());
        assertTrue(match("shop", "/products/").isEmpty());
    }

    @Test
    void theSitesOfTwoProjectsDoNotSeeEachOther() {
        routes.register(route("shop", "shop.HomePage", "/"));
        routes.register(route("blog", "blog.HomePage", "/"));

        assertEquals("blog.HomePage", match("blog", "/").orElseThrow()
                                                        .route()
                                                        .fqn());
        assertTrue(match("docs", "/").isEmpty());
        assertTrue(routes.of("docs")
                         .isEmpty());
    }

    @Test
    void twoPagesOfAProjectCannotAnswerTheSameRoute() {
        routes.register(route("shop", "shop.ProductPage", "/product/{slug}"));

        IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, () -> routes.register(route("shop", "shop.OtherPage", "/product/{slug}")));

        assertTrue(refused.getMessage()
                          .contains("shop.ProductPage"),
                refused.getMessage());
        assertEquals(1, routes.of("shop")
                              .size());
    }

    @Test
    void aClassRegisteredAgainReplacesItsOwnPage() {
        routes.register(route("shop", "shop.ProductPage", "/product/{slug}"));
        routes.register(route("shop", "shop.ProductPage", "/item/{slug}"));

        assertEquals(List.of("/item/{slug}"), routes.of("shop")
                                                    .stream()
                                                    .map(route -> route.pattern()
                                                                       .getPatternString())
                                                    .toList());
    }

    @Test
    void aPageThatLeftIsNoLongerAnsweredAndAProjectWithoutPagesHasNoSite() {
        routes.register(route("shop", "shop.HomePage", "/"));
        routes.register(route("shop", "shop.ProductsPage", "/products"));

        routes.unregister("shop", "shop.ProductsPage");
        assertTrue(match("shop", "/products").isEmpty());
        assertEquals(1, routes.of("shop")
                              .size());

        routes.unregister("shop", "shop.HomePage");
        routes.unregister("shop", "shop.NeverThere");
        assertTrue(routes.of("shop")
                         .isEmpty());
    }

    @Test
    void theReplacementOfThePagesIsMarkedFromItsStartToItsEnd() {
        assertFalse(routes.isInstalling());

        routes.installing(true);
        assertTrue(routes.isInstalling());

        routes.installing(false);
        assertFalse(routes.isInstalling());
    }
}
