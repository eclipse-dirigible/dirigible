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

import java.lang.reflect.Modifier;
import java.util.Set;

import org.eclipse.dirigible.components.engine.pages.template.PageTemplates;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.spi.JavaClassConsumer;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Turns the applications' {@link PageHandler} beans into the pages of their sites. It is a consumer
 * of the client-Java engine, and for one reason: only there is a class known together with the
 * project it belongs to, which is where a page is served and where its files are read from.
 *
 * <p>
 * A handler that cannot become a page - it is no bean, its route is no route, another page already
 * answers it - is reported and skipped; the other pages of the site are unaffected.
 *
 * <p>
 * Every generation of the applications' code replaces the classes of the page data, so at its end
 * everything built against the previous ones is dropped: the compiled page files, which remember
 * how they read those classes, and the parsed message catalogs.
 */
@Component
@Order(350) // After the entities and the controllers a page reads through, before the jobs and the listeners.
class PageClassConsumer implements JavaClassConsumer {

    private static final Logger LOGGER = LoggerFactory.getLogger(PageClassConsumer.class);

    /** The paths of a site the engine answers itself. */
    private static final Set<String> RESERVED = Set.of(PageDispatcher.SITEMAP, PageDispatcher.ROBOTS);

    private final ComponentContainer componentContainer;

    private final PageRoutes routes;

    private final PageTemplates templates;

    private final PageCatalogs catalogs;

    PageClassConsumer(ComponentContainer componentContainer, PageRoutes routes, PageTemplates templates, PageCatalogs catalogs) {
        this.componentContainer = componentContainer;
        this.routes = routes;
        this.templates = templates;
        this.catalogs = catalogs;
    }

    @Override
    public boolean accepts(Class<?> clazz) {
        return PageHandler.class.isAssignableFrom(clazz) && !clazz.isInterface() && !Modifier.isAbstract(clazz.getModifiers());
    }

    @Override
    public void beginGeneration() {
        routes.installing(true);
    }

    @Override
    public void endGeneration() {
        templates.reset();
        catalogs.clear();
        routes.installing(false);
    }

    @Override
    public void onClassLoaded(LoadedClass info) {
        Object instance = componentContainer.instanceOf(info.type())
                                            .orElse(null);
        if (!(instance instanceof PageHandler handler)) {
            LOGGER.error("Page handler [{}] was not instantiated as a bean - a PageHandler must be a @Component; skipped", info.fqn());
            return;
        }
        try {
            String path = PageInvocation.call(info.loader(), null, handler::path);
            routes.register(new PageRoute(info.project(), info.fqn(), parse(path), handler, info.loader()));
            LOGGER.info("Registered page [{}] of project [{}], answered by [{}]", path, info.project(), info.fqn());
        } catch (RuntimeException e) {
            LOGGER.error("Page handler [{}] of project [{}] is skipped: {}", info.fqn(), info.project(), e.getMessage(), e);
        }
    }

    @Override
    public void onClassUnloaded(LoadedClass info) {
        routes.unregister(info.project(), info.fqn());
    }

    private static PathPattern parse(String path) {
        if (path == null || !path.startsWith("/")) {
            throw new IllegalArgumentException("the route [" + path + "] must start with [/]");
        }
        if (RESERVED.contains(path)) {
            throw new IllegalArgumentException("the route [" + path + "] is answered by the platform");
        }
        return PathPatternParser.defaultInstance.parse(path);
    }
}
