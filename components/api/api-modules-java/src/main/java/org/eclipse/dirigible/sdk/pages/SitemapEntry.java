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

import java.time.Instant;
import java.util.Objects;

/**
 * One address of a site's {@code sitemap.xml}.
 *
 * @param path the path of the page relative to the site, starting with {@code /}
 * @param lastModified when the page's content last changed, or {@code null} when that is not known
 *        - a date is never made up
 */
public record SitemapEntry(String path, Instant lastModified) {

    /**
     * Creates an entry.
     *
     * @param path the path of the page relative to the site
     * @param lastModified when the page's content last changed, may be {@code null}
     */
    public SitemapEntry {
        Objects.requireNonNull(path, "path");
    }

    /**
     * An entry whose last change is not known.
     *
     * @param path the path of the page relative to the site, starting with {@code /}
     * @return the entry
     */
    public static SitemapEntry of(String path) {
        return new SitemapEntry(path, null);
    }
}
