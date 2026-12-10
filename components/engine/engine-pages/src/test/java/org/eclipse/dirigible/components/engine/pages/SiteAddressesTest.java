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

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SiteAddressesTest {

    private final SiteAddresses addresses = new SiteAddresses();

    private static MockHttpServletRequest request(String scheme, String host, int port) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/public/pages/shop/");
        request.setScheme(scheme);
        request.setServerName(host);
        request.setServerPort(port);
        return request;
    }

    @AfterEach
    void restoreConfiguration() {
        Configuration.remove(DirigibleConfig.PAGES_SITES.getKey());
        Configuration.remove(DirigibleConfig.APP_BASE_URL.getKey());
        Configuration.remove(DirigibleConfig.HOST.getKey());
    }

    @Test
    void aSiteAtTheRootOfItsDomainWritesItsLinksFromTheRoot() {
        Configuration.set(DirigibleConfig.PAGES_SITES.getKey(), "shop=https://shop.example.com/");

        SiteAddress address = addresses.of("shop", request("http", "internal", 8080));

        assertTrue(address.configured());
        assertEquals("/", address.page("/"));
        assertEquals("/product/blue-shirt", address.page("/product/blue-shirt"));
        assertEquals("https://shop.example.com/product/blue-shirt", address.address("/product/blue-shirt"));
        assertEquals("https://shop.example.com/sitemap.xml", address.address("/sitemap.xml"));
    }

    @Test
    void aSiteUnderAPathOfItsDomainWritesItsLinksUnderThatPath() {
        Configuration.set(DirigibleConfig.PAGES_SITES.getKey(), "shop=https://example.com:8443/store//");

        SiteAddress address = addresses.of("shop", request("http", "internal", 8080));

        assertEquals("/store/", address.page("/"));
        assertEquals("/store/products", address.page("/products"));
        assertEquals("https://example.com:8443/store/products", address.address("/products"));
    }

    @Test
    void eachProjectHasItsOwnAddress() {
        Configuration.set(DirigibleConfig.PAGES_SITES.getKey(), "shop=https://shop.example.com, blog = https://blog.example.com");

        assertEquals("https://shop.example.com", addresses.of("shop", request("http", "internal", 80))
                                                          .origin());
        assertEquals("https://blog.example.com", addresses.of("blog", request("http", "internal", 80))
                                                          .origin());
        assertFalse(addresses.of("docs", request("http", "internal", 80))
                             .configured());
    }

    @Test
    void aSiteWithoutAnAddressIsServedUnderThePlatformPrefixAtTheOriginOfTheRequest() {
        SiteAddress address = addresses.of("shop", request("http", "localhost", 8080));

        assertFalse(address.configured());
        assertEquals("/public/pages/shop/", address.page("/"));
        assertEquals("/public/pages/shop/products", address.page("/products"));
        assertEquals("http://localhost:8080/public/pages/shop/products", address.address("/products"));
        assertEquals("https://shop.example.com", addresses.of("shop", request("https", "shop.example.com", 443))
                                                          .origin());
        assertEquals("http://shop.example.com", addresses.of("shop", request("http", "shop.example.com", 80))
                                                         .origin());
    }

    @Test
    void aSiteWithoutAnAddressPrefersTheConfiguredOriginOfTheApplication() {
        Configuration.set(DirigibleConfig.HOST.getKey(), "https://host.example.com");
        assertEquals("https://host.example.com", addresses.of("shop", request("http", "localhost", 8080))
                                                          .origin());

        Configuration.set(DirigibleConfig.APP_BASE_URL.getKey(), "https://app.example.com/");
        assertEquals("https://app.example.com", addresses.of("shop", request("http", "localhost", 8080))
                                                         .origin());
    }

    @Test
    void anAddressThatIsNoHttpAddressLeavesTheSiteWithoutOne() {
        Configuration.set(DirigibleConfig.PAGES_SITES.getKey(), "shop=shop.example.com,blog=ftp://blog.example.com,docs=http://bad host/");

        assertFalse(addresses.of("shop", request("http", "localhost", 8080))
                             .configured());
        assertFalse(addresses.of("blog", request("http", "localhost", 8080))
                             .configured());
        assertFalse(addresses.of("docs", request("http", "localhost", 8080))
                             .configured());
    }

    @Test
    void theStaticFilesOfAProjectAreLinkedWhereTheWebEngineServesThem() {
        SiteAddress address = addresses.of("shop", request("http", "localhost", 8080));

        assertEquals("/public/web/shop/assets/css/site.css", address.asset("assets/css/site.css"));
        assertEquals("/public/web/shop/assets/css/site.css", address.asset("/assets/css/site.css"));
    }

    @Test
    void thePublicFilesOfAProjectAreLinkedWhereTheDocumentStoreServesThemEachSegmentEncoded() {
        Configuration.set(DirigibleConfig.PAGES_SITES.getKey(), "shop=https://shop.example.com");
        SiteAddress address = addresses.of("shop", request("http", "internal", 8080));

        assertEquals("/public/files/shop/shop/images/logo.png", address.file("/shop/images/logo.png"));
        assertEquals("/public/files/shop/shop/leaflets/Spring%20sale%20%231%3F.pdf", address.file("/shop/leaflets/Spring sale #1?.pdf"));
    }

    @Test
    void aLinkIsMadeAbsoluteWithTheOriginOfTheSite() {
        Configuration.set(DirigibleConfig.PAGES_SITES.getKey(), "shop=https://shop.example.com");
        SiteAddress address = addresses.of("shop", request("http", "internal", 8080));

        assertEquals("https://shop.example.com/public/web/shop/assets/og.png", address.absolute("/public/web/shop/assets/og.png"));
        assertEquals("https://cdn.example.com/og.png", address.absolute("https://cdn.example.com/og.png"));
        assertThrows(IllegalArgumentException.class, () -> address.absolute("assets/og.png"));
    }
}
