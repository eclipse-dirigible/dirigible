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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URL;
import java.net.URLClassLoader;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.eclipse.dirigible.components.engine.pages.template.TestTemplates;
import org.eclipse.dirigible.components.registry.accessor.RegistryAccessor;
import org.eclipse.dirigible.components.security.domain.Access;
import org.eclipse.dirigible.components.security.verifier.AccessVerifier;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;
import org.eclipse.dirigible.sdk.pages.SitemapContributor;
import org.eclipse.dirigible.sdk.pages.SitemapEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.PathContainer;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.util.pattern.PathPatternParser;

class PageDispatcherTest {

    private static final String PROJECT = TestTemplates.PROJECT;

    /** A page whose route and whose answer the test decides. */
    private static class TestPage implements PageHandler {

        private final String path;

        private final Function<PageRequest, PageResult> answer;

        TestPage(String path, Function<PageRequest, PageResult> answer) {
            this.path = path;
            this.answer = answer;
        }

        @Override
        public String path() {
            return path;
        }

        @Override
        public PageResult render(PageRequest request) {
            return answer.apply(request);
        }
    }

    /** A page that lists its own addresses in the sitemap. */
    private static final class ListedPage extends TestPage implements SitemapContributor {

        private final List<SitemapEntry> entries;

        ListedPage(String path, List<SitemapEntry> entries) {
            super(path, request -> PageResult.notFound());
            this.entries = entries;
        }

        @Override
        public List<SitemapEntry> sitemapEntries() {
            if (entries == null) {
                throw new IllegalStateException("the catalogue is down");
            }
            return entries;
        }
    }

    private final TestTemplates.Files files = new TestTemplates.Files();

    private final PageRoutes routes = new PageRoutes();

    private final ClassLoader loader = new URLClassLoader(new URL[0], getClass().getClassLoader());

    private final AccessVerifier accessVerifier = mock(AccessVerifier.class);

    private PageDispatcher dispatcher;

    @BeforeEach
    void createDispatcher() {
        ICollection none = mock(ICollection.class);
        when(none.exists()).thenReturn(false);
        IRepository repository = mock(IRepository.class);
        when(repository.getCollection(anyString())).thenReturn(none);
        RegistryAccessor registry = mock(RegistryAccessor.class);
        when(registry.getRepository()).thenReturn(repository);
        dispatcher = new PageDispatcher(routes, TestTemplates.over(files), new PageCatalogs(registry), new SiteAddresses(),
                new ReservedRoutes(accessVerifier));
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg-BG");
    }

    @AfterEach
    void restoreConfiguration() {
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
        Configuration.remove(DirigibleConfig.PAGES_SITES.getKey());
    }

    private void page(String name, String path, Function<PageRequest, PageResult> answer) {
        register(name, new TestPage(path, answer));
    }

    private void register(String name, PageHandler handler) {
        routes.register(new PageRoute(PROJECT, "shop." + name, PathPatternParser.defaultInstance.parse(handler.path()), handler, loader));
    }

    private PageResponse get(String path) {
        return get(path, new MockHttpServletRequest("GET", "/public/pages/" + PROJECT + path));
    }

    private PageResponse get(String path, MockHttpServletRequest request) {
        request.setServerName("localhost");
        request.setServerPort(8080);
        return dispatcher.dispatch(PROJECT, PathContainer.parsePath(path), request, PageAccess.PUBLIC);
    }

    private PageResponse getSecured(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/services/pages/" + PROJECT + path);
        request.setServerName("localhost");
        request.setServerPort(8080);
        return dispatcher.dispatch(PROJECT, PathContainer.parsePath(path), request, PageAccess.SECURED);
    }

    /** An access constraint of the project deciding for a path of its site, with the role it names. */
    private void constrain(String path, String role) {
        Access constraint = new Access("/" + PROJECT + "/security/site.access", "site", null, "HTTP", "/" + PROJECT + path, "GET", role);
        when(accessVerifier.getMatchingSecurityAccesses("HTTP", "/" + PROJECT + path, "GET")).thenReturn(List.of(constraint));
    }

    private void configureAddress() {
        Configuration.set(DirigibleConfig.PAGES_SITES.getKey(), PROJECT + "=https://shop.example.com");
    }

    @Test
    void aPageIsRenderedWithTheDataItsHandlerAnswers() {
        files.put("pages/product.ssr.html",
                "<h1>{{ product }}</h1><a href=\"{{ url('/products') }}\">{{ t('shop:all', 'All products') }}</a>");
        page("ProductPage", "/product/{slug}", request -> PageResult.view("pages/product.ssr.html")
                                                                    .with("product", request.pathParam("slug")));

        PageResponse response = get("/product/blue-shirt");

        assertEquals(200, response.status());
        assertEquals("<h1>blue-shirt</h1><a href=\"/public/pages/shop/products\">All products</a>", response.body());
        assertEquals(PageResponse.HTML, response.contentType());
        assertEquals("en", response.language());
        assertEquals(PageResponse.REVALIDATE, response.cacheControl());
        assertNull(response.location());
    }

    @Test
    void aSiteWithoutAnAddressIsKeptOutOfSearchEnginesAndOneWithItIsOffered() {
        files.put("pages/home.ssr.html", "{{ page.indexable }} {{ page.canonical }} {{ url('/') }}");
        page("HomePage", "/", request -> PageResult.view("pages/home.ssr.html"));

        PageResponse unconfigured = get("/");
        assertTrue(unconfigured.noIndex());
        assertEquals("false http://localhost:8080/public/pages/shop/ /public/pages/shop/", unconfigured.body());

        configureAddress();
        PageResponse configured = get("/");
        assertFalse(configured.noIndex());
        assertEquals("true https://shop.example.com/ /", configured.body());
    }

    @Test
    void aHandlerDecidesTheCachingTheIndexingAndTheCanonicalAddressOfItsPage() {
        configureAddress();
        files.put("pages/list.ssr.html", "{{ page.canonical }} {{ page.indexable }}");
        page("ListPage", "/products", request -> PageResult.view("pages/list.ssr.html")
                                                           .canonical("/products?sort=name")
                                                           .cacheControl("public, max-age=60"));
        page("SearchPage", "/search", request -> PageResult.view("pages/list.ssr.html")
                                                           .noIndex());

        PageResponse list = get("/products");
        assertEquals("https://shop.example.com/products?sort=name true", list.body());
        assertEquals("public, max-age=60", list.cacheControl());
        assertFalse(list.noIndex());

        PageResponse search = get("/search");
        assertEquals("https://shop.example.com/search false", search.body());
        assertTrue(search.noIndex());
    }

    @Test
    void theHandlerSeesThePathItsVariablesTheQueryAndTheLanguage() {
        AtomicReference<PageRequest> seen = new AtomicReference<>();
        page("ProductPage", "/product/{slug}", request -> {
            seen.set(request);
            return PageResult.notFound();
        });
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/public/pages/shop/product/blue-shirt");
        request.addParameter("size", "M", "L");

        get("/product/blue-shirt", request);

        assertEquals("/product/blue-shirt", seen.get()
                                                .path());
        assertEquals("blue-shirt", seen.get()
                                       .pathParam("slug"));
        assertEquals(Optional.of("M"), seen.get()
                                           .queryParam("size"));
        assertEquals(List.of("M", "L"), seen.get()
                                            .queryParams()
                                            .get("size"));
        assertEquals("en", seen.get()
                               .language());
    }

    @Test
    void thePageOfALanguageRouteIsInThatLanguageWhateverTheVisitorAsksFor() {
        files.put("pages/products.ssr.html", "{{ page.language }}/{{ bound }}");
        AtomicReference<String> language = new AtomicReference<>();
        page("LocalizedProductsPage", "/{language}/products", request -> {
            language.set(request.language());
            return PageResult.view("pages/products.ssr.html")
                             .with("bound", ThreadLanguage.get()
                                                          .orElse("none"));
        });
        page("ProductsPage", "/products", request -> PageResult.view("pages/products.ssr.html")
                                                               .with("bound", ThreadLanguage.get()
                                                                                            .orElse("none")));
        MockHttpServletRequest german = new MockHttpServletRequest("GET", "/public/pages/shop/products");
        german.addHeader("Accept-Language", "de");

        PageResponse bulgarian = get("/bg/products");
        assertEquals("bg-BG/bg-BG", bulgarian.body());
        assertEquals("bg-BG", bulgarian.language());
        assertEquals("bg-BG", language.get());
        assertEquals("en/en", get("/products", german).body());
        assertEquals(404, get("/fr/products").status());
        assertTrue(ThreadLanguage.get()
                                 .isEmpty());
    }

    @Test
    void theApplicationCodeRunsWithItsOwnClassLoaderWhichIsThenRestored() {
        AtomicReference<ClassLoader> seen = new AtomicReference<>();
        page("HomePage", "/", request -> {
            seen.set(Thread.currentThread()
                           .getContextClassLoader());
            return PageResult.notFound();
        });
        ClassLoader before = Thread.currentThread()
                                   .getContextClassLoader();

        get("/");

        assertSame(loader, seen.get());
        assertSame(before, Thread.currentThread()
                                 .getContextClassLoader());
    }

    @Test
    void aPageThatDoesNotExistIsARealNotFoundWithTheSitesOwnPage() {
        page("ProductPage", "/product/{slug}", request -> PageResult.notFound()
                                                                    .with("wanted", request.pathParam("slug")));

        PageResponse plain = get("/product/gone");
        assertEquals(404, plain.status());
        assertTrue(plain.body()
                        .contains("<h1>Not Found</h1>"),
                plain.body());
        assertTrue(plain.noIndex());

        files.put("pages/404.ssr.html", "<h1>No such page</h1>{{ page.status }} {{ page.path }}");
        assertEquals("<h1>No such page</h1>404 /product/gone", get("/product/gone").body());
        PageResponse unrouted = get("/nothing/here");
        assertEquals(404, unrouted.status());
        assertEquals("<h1>No such page</h1>404 /nothing/here", unrouted.body());
        assertEquals("en", unrouted.language());
    }

    @Test
    void aProjectWithoutPagesIsNotFound() {
        PageResponse response =
                dispatcher.dispatch("unknown", PathContainer.parsePath("/"), new MockHttpServletRequest("GET", "/"), PageAccess.PUBLIC);

        assertEquals(404, response.status());
        assertTrue(response.noIndex());
    }

    @Test
    void aPageRemovedForGoodIsGoneWithItsOwnPageOrTheNotFoundOne() {
        page("OldPage", "/old", request -> PageResult.gone());

        assertEquals(410, get("/old").status());
        assertTrue(get("/old").body()
                              .contains("<h1>Gone</h1>"));

        files.put("pages/404.ssr.html", "not found page {{ page.status }}");
        assertEquals("not found page 410", get("/old").body());

        files.put("pages/410.ssr.html", "gone page");
        assertEquals("gone page", get("/old").body());
        assertEquals(410, get("/old").status());
    }

    @Test
    void aRedirectLeadsToAPageOfTheSiteOrToAnotherAddress() {
        page("MovedPage", "/old-products", request -> PageResult.permanentRedirect("/products"));
        page("CampaignPage", "/campaign", request -> PageResult.redirect("https://partner.example.com/offer"));

        PageResponse moved = get("/old-products");
        assertEquals(301, moved.status());
        assertEquals("/public/pages/shop/products", moved.location());
        assertEquals("", moved.body());

        PageResponse campaign = get("/campaign");
        assertEquals(302, campaign.status());
        assertEquals("https://partner.example.com/offer", campaign.location());

        configureAddress();
        assertEquals("/products", get("/old-products").location());
    }

    @Test
    void whateverFailsIsAnErrorPageThatSaysNothingAboutTheFailure() {
        files.put("pages/broken.ssr.html", "<p>{{ unknownName }}</p>");
        page("ThrowingPage", "/throws", request -> {
            throw new IllegalStateException("database password is hunter2");
        });
        page("BrokenPage", "/broken", request -> PageResult.view("pages/broken.ssr.html"));
        page("MissingPage", "/missing", request -> PageResult.view("pages/not-there.ssr.html"));
        page("NothingPage", "/nothing", request -> null);
        page("ReservedPage", "/reserved", request -> PageResult.view("pages/broken.ssr.html")
                                                               .with("page", "mine"));
        page("LostPage", "/lost", request -> PageResult.redirect("products"));
        page("OddPage", "/odd", request -> PageResult.view("../other/pages/x.ssr.html"));

        for (String path : List.of("/throws", "/broken", "/missing", "/nothing", "/reserved", "/lost", "/odd")) {
            PageResponse response = get(path);
            assertEquals(500, response.status(), path);
            assertEquals(PageResponse.NEVER_STORED, response.cacheControl(), path);
            assertTrue(response.noIndex(), path);
            assertTrue(response.body()
                               .contains("<h1>Internal Server Error</h1>"),
                    path);
            assertFalse(response.body()
                                .contains("hunter2"),
                    path);
            assertFalse(response.body()
                                .contains("unknownName"),
                    path);
        }
    }

    @Test
    void theSitesOwnErrorPageIsUsedAndItsOwnFailureFallsBackToThePlainOne() {
        page("ThrowingPage", "/throws", request -> {
            throw new IllegalStateException("down");
        });

        files.put("pages/500.ssr.html", "<h1>Sorry</h1>{{ page.status }}");
        PageResponse own = get("/throws");
        assertEquals(500, own.status());
        assertEquals("<h1>Sorry</h1>500", own.body());
        assertEquals(PageResponse.NEVER_STORED, own.cacheControl());

        files.put("pages/500.ssr.html", "{{ alsoBroken }}");
        PageResponse plain = get("/throws");
        assertEquals(500, plain.status());
        assertTrue(plain.body()
                        .contains("<h1>Internal Server Error</h1>"));
    }

    @Test
    void whileThePagesAreBeingReplacedAMissIsWorthRepeatingNotNotFound() {
        page("HomePage", "/", request -> PageResult.notFound());
        routes.installing(true);

        PageResponse missing = get("/products");
        assertEquals(503, missing.status());
        assertEquals(5, missing.retryAfterSeconds());
        assertEquals(PageResponse.NEVER_STORED, missing.cacheControl());
        assertEquals(503,
                dispatcher.dispatch("unknown", PathContainer.parsePath("/"), new MockHttpServletRequest("GET", "/"), PageAccess.PUBLIC)
                          .status());

        routes.installing(false);
        assertEquals(404, get("/products").status());
    }

    @Test
    void theSitemapListsThePagesWithoutVariablesAndWhatTheOthersName() {
        configureAddress();
        page("HomePage", "/", request -> PageResult.notFound());
        page("ProductsPage", "/products", request -> PageResult.notFound());
        page("LocalizedPage", "/{language}/about", request -> PageResult.notFound());
        register("ProductPage", new ListedPage("/product/{slug}",
                List.of(SitemapEntry.of("/product/blue-shirt"), new SitemapEntry("/product/hat", Instant.parse("2026-12-09T10:15:30Z")))));
        register("HiddenPage", new ListedPage("/internal", List.of()));
        register("FailingPage", new ListedPage("/news/{id}", null));

        PageResponse sitemap = get("/sitemap.xml");

        assertEquals(200, sitemap.status());
        assertEquals(PageResponse.XML, sitemap.contentType());
        assertEquals(List.of("https://shop.example.com/", "https://shop.example.com/product/blue-shirt",
                "https://shop.example.com/product/hat", "https://shop.example.com/products"), locationsOf(sitemap.body()));
        assertTrue(sitemap.body()
                          .contains("<lastmod>2026-12-09T10:15:30Z</lastmod>"));
    }

    @Test
    void theRobotsFileFollowsWhetherTheSiteHasAnAddress() {
        page("HomePage", "/", request -> PageResult.notFound());

        PageResponse closed = get("/robots.txt");
        assertEquals(PageResponse.TEXT, closed.contentType());
        assertEquals("User-agent: *\nDisallow: /\n", closed.body());

        configureAddress();
        assertEquals("User-agent: *\nAllow: /\nSitemap: https://shop.example.com/sitemap.xml\n", get("/robots.txt").body());
    }

    private static List<String> locationsOf(String sitemap) {
        return sitemap.lines()
                      .filter(line -> line.contains("<loc>"))
                      .map(line -> line.substring(line.indexOf("<loc>") + 5, line.indexOf("</loc>")))
                      .sorted()
                      .toList();
    }

    @Test
    void aSecuredPageIsRenderedTheSameWayWithLinksAndAssetsThatStaySecured() {
        configureAddress();
        files.put("pages/account.ssr.html", "{{ page.canonical }} {{ url('/orders') }} {{ asset('assets/site.css') }}");
        page("AccountPage", "/account", request -> PageResult.view("pages/account.ssr.html"));

        PageResponse response = getSecured("/account");

        assertEquals(200, response.status());
        assertEquals("http://localhost:8080/services/pages/shop/account /services/pages/shop/orders /services/web/shop/assets/site.css",
                response.body(), "the public address of the site does not apply to its secured pages");
        assertTrue(response.noIndex());
        assertEquals(PageAccess.PRIVATE_REVALIDATE, response.cacheControl());
    }

    @Test
    void aSecuredPageIsNeverKeptByASharedCacheWhateverItsHandlerAsks() {
        files.put("pages/list.ssr.html", "orders");
        page("OrdersPage", "/orders", request -> PageResult.view("pages/list.ssr.html")
                                                           .cacheControl("public, max-age=60"));

        PageResponse response = getSecured("/orders");

        assertEquals("private, max-age=60", response.cacheControl());
        assertTrue(response.noIndex());
    }

    @Test
    void aSecuredRedirectAndNotFoundStayPrivateAndUnderTheSecuredPrefix() {
        page("MovedPage", "/old", request -> PageResult.permanentRedirect("/new"));

        PageResponse moved = getSecured("/old");
        assertEquals(301, moved.status());
        assertEquals("/services/pages/shop/new", moved.location());

        PageResponse missing = getSecured("/nowhere");
        assertEquals(404, missing.status());
        assertTrue(missing.noIndex());
        assertEquals(PageAccess.PRIVATE_REVALIDATE, missing.cacheControl());
    }

    @Test
    void aSecuredSiteHasNoSitemapAndNoRobotsFile() {
        configureAddress();
        page("HomePage", "/", request -> PageResult.notFound());

        assertEquals(404, getSecured("/sitemap.xml").status());
        assertEquals(404, getSecured("/robots.txt").status());
    }

    @Test
    void aRouteAnAccessConstraintReservesForARoleIsNoPageOfThePublicSite() {
        files.put("pages/admin.ssr.html", "admin area");
        files.put("pages/404.ssr.html", "<h1>No such page</h1>{{ page.path }}");
        page("AdminPage", "/admin/{section}", request -> {
            throw new AssertionError("the handler of a reserved route must not run for the public site");
        });
        constrain("/admin/users", "ShopAdministrator");

        PageResponse response = get("/admin/users");

        assertEquals(404, response.status());
        assertEquals("<h1>No such page</h1>/admin/users", response.body());
        assertEquals(get("/nothing/here").noIndex(), response.noIndex());
        assertEquals(get("/nothing/here").cacheControl(), response.cacheControl());
    }

    @Test
    void aReservedRouteIsFoundByItsDecodedPath() {
        files.put("pages/admin.ssr.html", "admin area");
        page("AdminPage", "/admin", request -> PageResult.view("pages/admin.ssr.html"));
        constrain("/admin", "ShopAdministrator");

        assertEquals(404, get("/%61dmin").status());
    }

    @Test
    void aReservedRouteIsStillServedUnderTheSecuredPrefix() {
        files.put("pages/admin.ssr.html", "admin area");
        page("AdminPage", "/admin", request -> PageResult.view("pages/admin.ssr.html"));
        constrain("/admin", "ShopAdministrator");

        PageResponse response = getSecured("/admin");

        assertEquals(200, response.status());
        assertEquals("admin area", response.body());
    }

    @Test
    void aRouteWithAPublicConstraintOrNoneStaysAPublicPage() {
        files.put("pages/open.ssr.html", "open");
        page("OpenPage", "/open", request -> PageResult.view("pages/open.ssr.html"));
        page("FreePage", "/free", request -> PageResult.view("pages/open.ssr.html"));
        constrain("/open", "Public");

        assertEquals(200, get("/open").status());
        assertEquals(200, get("/free").status());
    }

    @Test
    void theSitemapLeavesOutAReservedRoute() {
        configureAddress();
        page("ProductsPage", "/products", request -> PageResult.notFound());
        page("AdminPage", "/admin", request -> PageResult.notFound());
        register("ReportsPage",
                new ListedPage("/reports/{name}", List.of(SitemapEntry.of("/reports/sales"), SitemapEntry.of("/reports/open"))));
        register("OffersPage", new ListedPage("/offers/{name}", List.of(SitemapEntry.of("/offers/100%"))));
        constrain("/admin", "ShopAdministrator");
        constrain("/reports/sales", "ShopAdministrator");

        assertEquals(List.of("https://shop.example.com/products", "https://shop.example.com/reports/open"),
                locationsOf(get("/sitemap.xml").body()).stream()
                                                       .sorted()
                                                       .toList());
    }
}
