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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.dirigible.sdk.pages.SitemapEntry;
import org.junit.jupiter.api.Test;

class SitemapWriterTest {

    private static final SiteAddress SHOP = new SiteAddress("shop", "https://shop.example.com", "", true, PageAccess.PUBLIC);

    private static final SiteAddress UNCONFIGURED =
            new SiteAddress("shop", "http://localhost:8080", "/public/pages/shop", false, PageAccess.PUBLIC);

    @Test
    void aSitemapListsTheAbsoluteAddressOfEachPage() {
        String sitemap = SitemapWriter.sitemap(SHOP, List.of(SitemapEntry.of("/"), SitemapEntry.of("/products"),
                new SitemapEntry("/product/blue-shirt", Instant.parse("2026-12-09T10:15:30.123Z"))));

        assertEquals("""
                <?xml version="1.0" encoding="UTF-8"?>
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <url><loc>https://shop.example.com/</loc></url>
                  <url><loc>https://shop.example.com/products</loc></url>
                  <url><loc>https://shop.example.com/product/blue-shirt</loc><lastmod>2026-12-09T10:15:30Z</lastmod></url>
                </urlset>
                """, sitemap);
    }

    @Test
    void anAddressIsEscapedForXml() {
        String sitemap = SitemapWriter.sitemap(SHOP, List.of(SitemapEntry.of("/search?q=a&sort=<price>")));

        assertTrue(sitemap.contains("<loc>https://shop.example.com/search?q=a&amp;sort=&lt;price&gt;</loc>"), sitemap);
    }

    @Test
    void aSitemapWithoutPagesIsStillASitemap() {
        assertEquals("""
                <?xml version="1.0" encoding="UTF-8"?>
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                </urlset>
                """, SitemapWriter.sitemap(SHOP, List.of()));
    }

    @Test
    void aSitemapHoldsNoMoreAddressesThanTheProtocolAllows() {
        List<SitemapEntry> entries = new ArrayList<>();
        for (int index = 0; index < SitemapWriter.MAX_ENTRIES + 2; index++) {
            entries.add(SitemapEntry.of("/product/" + index));
        }

        String sitemap = SitemapWriter.sitemap(SHOP, entries);

        assertTrue(sitemap.contains("/product/" + (SitemapWriter.MAX_ENTRIES - 1) + "</loc>"));
        assertFalse(sitemap.contains("/product/" + SitemapWriter.MAX_ENTRIES + "</loc>"));
    }

    @Test
    void theRobotsFileOfASiteWithAnAddressAllowsEverythingAndNamesTheSitemap() {
        assertEquals("User-agent: *\nAllow: /\nSitemap: https://shop.example.com/sitemap.xml\n", SitemapWriter.robots(SHOP));
    }

    @Test
    void theRobotsFileOfASiteWithoutAnAddressAllowsNothing() {
        assertEquals("User-agent: *\nDisallow: /\n", SitemapWriter.robots(UNCONFIGURED));
    }
}
