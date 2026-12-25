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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Who a site's pages are served to, which is decided by the prefix the request came in on - never
 * by the rendering, which is the same for both.
 */
enum PageAccess {

    /**
     * Anyone, under {@code /public/pages/}: the pages a search engine and a shared cache may keep. A
     * route a project's {@code .access} constraint reserves for a role is not one of them (see
     * {@link ReservedRoutes}).
     */
    PUBLIC("/public/pages/", "/public/web/"),

    /**
     * A signed-in user, under {@code /services/pages/}: the security chain requires the sign-in, a
     * project's {@code .access} constraints the roles. Such a page is never indexed and never kept by a
     * shared cache, and its links and assets stay under the secured prefix.
     */
    SECURED("/services/pages/", "/services/web/");

    /** The {@code Cache-Control} of a secured answer that names none of its own. */
    static final String PRIVATE_REVALIDATE = "private, no-cache";

    private static final String PUBLIC_DIRECTIVE = "public";

    private static final String PRIVATE_DIRECTIVE = "private";

    private static final String NO_STORE_DIRECTIVE = "no-store";

    private final String pagesPrefix;

    private final String assetsPrefix;

    PageAccess(String pagesPrefix, String assetsPrefix) {
        this.pagesPrefix = pagesPrefix;
        this.assetsPrefix = assetsPrefix;
    }

    /** What stands before a project's name in a link to one of its pages; ends with a slash. */
    String pagesPrefix() {
        return pagesPrefix;
    }

    /** What stands before a project's name in a link to one of its static files; ends with a slash. */
    String assetsPrefix() {
        return assetsPrefix;
    }

    /**
     * The {@code Cache-Control} a secured answer is sent with: the given one without {@code public},
     * and {@code private} unless the answer is not to be stored at all. A page rendered for one user
     * must never be kept by a cache it shares with others, whatever its handler asked for.
     *
     * @param cacheControl the {@code Cache-Control} the answer asks for; may be {@code null}
     * @return the {@code Cache-Control} to send
     */
    static String privately(String cacheControl) {
        if (cacheControl == null || cacheControl.isBlank()) {
            return PRIVATE_REVALIDATE;
        }
        List<String> directives = new ArrayList<>();
        boolean kept = true;
        for (String directive : cacheControl.split(",")) {
            String trimmed = directive.strip();
            String name = trimmed.toLowerCase(Locale.ROOT);
            if (trimmed.isEmpty() || PUBLIC_DIRECTIVE.equals(name)) {
                continue;
            }
            if (PRIVATE_DIRECTIVE.equals(name) || NO_STORE_DIRECTIVE.equals(name)) {
                kept = false;
            }
            directives.add(trimmed);
        }
        if (kept) {
            directives.addFirst(PRIVATE_DIRECTIVE);
        }
        return String.join(", ", directives);
    }
}
