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

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import tools.jackson.databind.ObjectMapper;

/** Page files held in memory, and the pieces a test needs to render them. */
public final class TestTemplates {

    /** The project the test files belong to. */
    public static final String PROJECT = "shop";

    private TestTemplates() {}

    /** Page files in memory; writing a file again gives it a new version, as a publish does. */
    public static final class Files implements TemplateSource {

        private final Map<String, String> contents = new HashMap<>();

        private final Map<String, Long> versions = new HashMap<>();

        private int reads;

        /**
         * Writes a file of the test project.
         *
         * @param path the path relative to the project
         * @param content the content
         * @return these files
         */
        public Files put(String path, String content) {
            String registryPath = "/" + PROJECT + "/" + path;
            contents.put(registryPath, content);
            versions.merge(registryPath, 1L, Long::sum);
            return this;
        }

        /**
         * Removes a file of the test project.
         *
         * @param path the path relative to the project
         */
        public void remove(String path) {
            contents.remove("/" + PROJECT + "/" + path);
        }

        /**
         * How often a file's content was read.
         *
         * @return the number of reads
         */
        public int reads() {
            return reads;
        }

        @Override
        public Version version(String path) {
            String content = contents.get(path);
            return content == null ? null : new Version(versions.get(path), content.length());
        }

        @Override
        public String read(String path) {
            reads++;
            return contents.get(path);
        }
    }

    /**
     * The page files over files in memory.
     *
     * @param files the files
     * @return the page files
     */
    public static PageTemplates over(Files files) {
        return new PageTemplates(files, new ObjectMapper());
    }

    /**
     * A render context whose links and texts show what they were asked for.
     *
     * @return the context, in English
     */
    public static RenderContext context() {
        return context(Locale.ENGLISH);
    }

    /**
     * A render context whose links and texts show what they were asked for.
     *
     * @param locale the locale numbers and dates are formatted in
     * @return the context
     */
    public static RenderContext context(Locale locale) {
        PageInfo page =
                new PageInfo("/products", "https://shop.example.com/products", locale.toLanguageTag(), List.of("en", "bg-BG"), true, 200);
        RenderContext.Links links = new RenderContext.Links() {

            @Override
            public String page(String path) {
                return "/site" + path;
            }

            @Override
            public String asset(String path) {
                return "/files/" + path;
            }

            @Override
            public String file(String path) {
                return "/stored" + path;
            }

            @Override
            public String absolute(String link) {
                return "https://shop.example.com" + link;
            }
        };
        return new RenderContext(page, locale, links, (key, fallback, parameters) -> key + "|" + fallback + "|" + parameters);
    }

    /**
     * Renders one file with data.
     *
     * @param source the content of the file
     * @param model the data
     * @return the rendered file
     */
    public static String render(String source, Map<String, Object> model) {
        return over(new Files().put("pages/page.ssr.html", source)).render(PROJECT, "pages/page.ssr.html", model, context());
    }
}
