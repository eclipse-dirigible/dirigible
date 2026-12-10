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

import java.time.temporal.ChronoUnit;
import java.util.List;

import org.eclipse.dirigible.sdk.pages.SitemapEntry;

/**
 * Writes the two files a search engine asks a site for: {@code sitemap.xml}, the addresses to
 * index, and {@code robots.txt}, which points at it.
 */
final class SitemapWriter {

    /** The most addresses the sitemap protocol allows in one file. */
    static final int MAX_ENTRIES = 50_000;

    private SitemapWriter() {}

    /**
     * Writes a sitemap.
     *
     * @param address where the site is reached
     * @param entries the pages to list; what exceeds {@link #MAX_ENTRIES} is left out
     * @return the sitemap
     */
    static String sitemap(SiteAddress address, List<SitemapEntry> entries) {
        StringBuilder xml = new StringBuilder(128 + 96 * Math.min(entries.size(), MAX_ENTRIES));
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
           .append("<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
        entries.stream()
               .limit(MAX_ENTRIES)
               .forEach(entry -> {
                   xml.append("  <url><loc>")
                      .append(escape(address.address(entry.path())))
                      .append("</loc>");
                   if (entry.lastModified() != null) {
                       xml.append("<lastmod>")
                          .append(entry.lastModified()
                                       .truncatedTo(ChronoUnit.SECONDS))
                          .append("</lastmod>");
                   }
                   xml.append("</url>\n");
               });
        return xml.append("</urlset>\n")
                  .toString();
    }

    /**
     * Writes a robots file: everything may be crawled and the sitemap is named, for a site with an
     * address of its own; nothing may be crawled, for one without.
     *
     * @param address where the site is reached
     * @return the robots file
     */
    static String robots(SiteAddress address) {
        if (!address.configured()) {
            return "User-agent: *\nDisallow: /\n";
        }
        return "User-agent: *\nAllow: /\nSitemap: " + address.address(PageDispatcher.SITEMAP) + "\n";
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("\"", "&quot;")
                    .replace("'", "&apos;");
    }
}
