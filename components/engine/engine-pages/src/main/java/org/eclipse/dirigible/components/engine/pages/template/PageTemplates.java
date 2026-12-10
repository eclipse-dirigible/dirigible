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

import java.util.Map;

import org.eclipse.dirigible.components.registry.accessor.RegistryAccessor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.cfg.MapperBuilder;

/**
 * The page files of the applications: compiles them, keeps them compiled, and renders them with the
 * data of a request.
 *
 * <p>
 * A page file is HTML with the data-filled regions written in the {@code ssr} tags - a loop, a
 * conditional, an include, a layout with its slots - and in double-brace interpolations. Everything
 * else in the file, the Alpine and Harmonia attributes included, reaches the browser exactly as
 * written; the file is never parsed as HTML.
 */
@Component
public class PageTemplates {

    private final TemplateStore store;

    private final PageExpressions expressions;

    private final TemplateRenderer renderer;

    /**
     * Creates the page files over the registry.
     *
     * @param registry the registry the files are read from
     * @param mappers the platform's JSON mapper, which the {@code json()} helper builds on
     */
    @Autowired
    public PageTemplates(RegistryAccessor registry, ObjectProvider<ObjectMapper> mappers) {
        this(new RegistryTemplateSource(registry.getRepository()), mappers.getIfAvailable(ObjectMapper::new));
    }

    /**
     * Creates the page files over a source - the unit tests hand it one.
     *
     * @param source where the files are read from
     * @param mapper the JSON mapper the {@code json()} helper builds on
     */
    PageTemplates(TemplateSource source, ObjectMapper mapper) {
        // A date is written as ISO-8601 whatever the platform's shared mapper does: it is what
        // structured data for search engines requires.
        ObjectMapper json = mapper.rebuild()
                                  .addModules(MapperBuilder.findModules())
                                  .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                                  .build();
        this.expressions = new PageExpressions(new PageFunctions(json));
        this.store = new TemplateStore(source, new TemplateCompiler(expressions));
        this.renderer = new TemplateRenderer(store, expressions);
    }

    /**
     * Renders a page.
     *
     * @param project the project the page file belongs to
     * @param view the page file, relative to the project, named {@code *.ssr.html}
     * @param model the page's data, by the names the file reads it by
     * @param context what the render knows beyond the data
     * @return the page
     * @throws PageTemplateException when a file is missing, does not compile, or an expression fails
     * @throws IllegalArgumentException when {@code view} is not the path of a page file
     */
    public String render(String project, String view, Map<String, Object> model, RenderContext context) {
        return renderer.render(project, TemplatePaths.normalize(view), model, context);
    }

    /**
     * Whether a project has a page file.
     *
     * @param project the project
     * @param view the page file, relative to the project
     * @return true when the file exists
     */
    public boolean exists(String project, String view) {
        return store.exists(project, TemplatePaths.normalize(view));
    }

    /**
     * Forgets the compiled files and how the classes of the page data were read. Called whenever the
     * applications' code is rebuilt: both hold on to the classes of the code they were built against,
     * which would otherwise never be released.
     */
    public void reset() {
        store.clear();
        expressions.reset();
    }
}
