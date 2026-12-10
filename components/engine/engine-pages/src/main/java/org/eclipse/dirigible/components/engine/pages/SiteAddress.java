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

import java.nio.charset.StandardCharsets;

import org.eclipse.dirigible.components.engine.pages.template.RenderContext;
import org.springframework.web.util.UriUtils;

/**
 * Where the site of a project is reached, and so how every link of its pages is written. It is the
 * one place a link is built: a site served at the root of its own domain and the same site reached
 * under the platform's prefix differ in this and in nothing else.
 *
 * @param project the project the site belongs to
 * @param origin the scheme and host the site is reached at, without a trailing slash
 * @param prefix what stands before a page's path in a link: empty for a site at the root of its
 *        domain, the platform's prefix otherwise; never ends with a slash
 * @param configured whether the address was configured for the site - a site without one is not
 *        offered to search engines
 */
record SiteAddress(String project, String origin, String prefix, boolean configured) implements RenderContext.Links {

    /** What stands before a project's static files in a link. */
    private static final String ASSETS_PREFIX = "/public/web/";

    /** What stands before a project's public files of the tenant's document store in a link. */
    private static final String FILES_PREFIX = "/public/files/";

    @Override
    public String page(String path) {
        return prefix + path;
    }

    @Override
    public String asset(String path) {
        return ASSETS_PREFIX + project + (path.startsWith("/") ? path : "/" + path);
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * Each segment of the path is percent-encoded: a stored file's name is the tenant's, spaces and
     * all.
     */
    @Override
    public String file(String path) {
        StringBuilder link = new StringBuilder(FILES_PREFIX).append(UriUtils.encodePathSegment(project, StandardCharsets.UTF_8));
        for (String segment : path.split("/")) {
            if (!segment.isEmpty()) {
                link.append('/')
                    .append(UriUtils.encodePathSegment(segment, StandardCharsets.UTF_8));
            }
        }
        return link.toString();
    }

    @Override
    public String absolute(String link) {
        if (link.startsWith("http://") || link.startsWith("https://")) {
            return link;
        }
        if (link.startsWith("/")) {
            return origin + link;
        }
        throw new IllegalArgumentException("[" + link + "] is neither an absolute address nor a link starting with [/]");
    }

    /**
     * The absolute address of a page of the site.
     *
     * @param path the page's path relative to the site, starting with {@code /}
     * @return the address
     */
    String address(String path) {
        return origin + page(path);
    }
}
