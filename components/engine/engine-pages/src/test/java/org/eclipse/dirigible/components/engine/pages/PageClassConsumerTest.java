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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.Optional;

import org.eclipse.dirigible.components.engine.pages.template.PageTemplates;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;
import org.junit.jupiter.api.Test;

class PageClassConsumerTest {

    /**
     * A page handler whose route is whatever the test says, read under the class loader the test
     * checks.
     */
    private static class RoutedPage implements PageHandler {

        private final String path;

        private ClassLoader loaderWhenAsked;

        RoutedPage(String path) {
            this.path = path;
        }

        @Override
        public String path() {
            loaderWhenAsked = Thread.currentThread()
                                    .getContextClassLoader();
            return path;
        }

        @Override
        public PageResult render(PageRequest request) {
            return PageResult.notFound();
        }
    }

    private static final class OtherPage extends RoutedPage {

        OtherPage(String path) {
            super(path);
        }
    }

    private abstract static class AbstractPage implements PageHandler {
    }

    private final ComponentContainer container = mock(ComponentContainer.class);

    private final PageRoutes routes = new PageRoutes();

    private final PageTemplates templates = mock(PageTemplates.class);

    private final PageCatalogs catalogs = mock(PageCatalogs.class);

    private final PageClassConsumer consumer = new PageClassConsumer(container, routes, templates, catalogs);

    private final ClassLoader loader = new URLClassLoader(new URL[0], getClass().getClassLoader());

    private LoadedClass loaded(Class<?> type, Object bean) {
        when(container.instanceOf(type)).thenReturn(Optional.ofNullable(bean));
        return new LoadedClass("shop", type.getName(), type, loader);
    }

    @Test
    void aConcretePageHandlerIsAcceptedAndNothingElse() {
        assertTrue(consumer.accepts(RoutedPage.class));
        assertFalse(consumer.accepts(PageHandler.class));
        assertFalse(consumer.accepts(AbstractPage.class));
        assertFalse(consumer.accepts(String.class));
    }

    @Test
    void aHandlerBeanBecomesAPageOfItsProject() {
        RoutedPage page = new RoutedPage("/product/{slug}");

        consumer.onClassLoaded(loaded(RoutedPage.class, page));

        PageRoute route = routes.of("shop")
                                .getFirst();
        assertEquals("/product/{slug}", route.pattern()
                                             .getPatternString());
        assertEquals(RoutedPage.class.getName(), route.fqn());
        assertSame(page, route.handler());
        assertSame(loader, route.loader());
    }

    @Test
    void theRouteIsAskedForUnderTheClassLoaderOfTheHandlerWhichIsThenRestored() {
        RoutedPage page = new RoutedPage("/");
        ClassLoader before = Thread.currentThread()
                                   .getContextClassLoader();

        consumer.onClassLoaded(loaded(RoutedPage.class, page));

        assertSame(loader, page.loaderWhenAsked);
        assertSame(before, Thread.currentThread()
                                 .getContextClassLoader());
    }

    @Test
    void aHandlerThatIsNoBeanIsSkipped() {
        consumer.onClassLoaded(loaded(RoutedPage.class, null));

        assertTrue(routes.of("shop")
                         .isEmpty());
    }

    @Test
    void aHandlerWhoseRouteIsNoRouteIsSkippedAndTheOthersStay() {
        consumer.onClassLoaded(loaded(RoutedPage.class, new RoutedPage("/products")));

        consumer.onClassLoaded(loaded(OtherPage.class, new OtherPage("products")));
        consumer.onClassLoaded(loaded(OtherPage.class, new OtherPage(null)));
        consumer.onClassLoaded(loaded(OtherPage.class, new OtherPage("/product/{slug")));
        consumer.onClassLoaded(loaded(OtherPage.class, new OtherPage("/sitemap.xml")));
        consumer.onClassLoaded(loaded(OtherPage.class, new OtherPage("/robots.txt")));
        consumer.onClassLoaded(loaded(OtherPage.class, new OtherPage("/products")));

        assertEquals(1, routes.of("shop")
                              .size());
        assertEquals(RoutedPage.class.getName(), routes.of("shop")
                                                       .getFirst()
                                                       .fqn());
    }

    @Test
    void aHandlerThatFailsToNameItsRouteIsSkipped() {
        PageHandler failing = new RoutedPage("/") {

            @Override
            public String path() {
                throw new IllegalStateException("no route today");
            }
        };

        consumer.onClassLoaded(loaded(failing.getClass(), failing));

        assertTrue(routes.of("shop")
                         .isEmpty());
    }

    @Test
    void aPageLeavesWithItsClass() {
        LoadedClass info = loaded(RoutedPage.class, new RoutedPage("/"));
        consumer.onClassLoaded(info);

        consumer.onClassUnloaded(info);

        assertTrue(routes.of("shop")
                         .isEmpty());
    }

    @Test
    void aGenerationIsMarkedWhileItIsInstalledAndDropsWhatWasBuiltAgainstTheOneBefore() {
        consumer.beginGeneration();
        assertTrue(routes.isInstalling());
        verify(templates, never()).reset();

        consumer.endGeneration();

        assertFalse(routes.isInstalling());
        verify(templates).reset();
        verify(catalogs).clear();
    }
}
