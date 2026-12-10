/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectDeployer;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.response.Response;

/**
 * The server-rendered pages of a published project, read the way a search engine reads them: over
 * HTTP, without a user and without running a script.
 * <p>
 * The fixture is a small shop - page handlers over an in-memory catalogue, page files with a
 * layout, a fragment and message catalogs. What is asserted is what makes such a site indexable:
 * the data is in the HTML, escaped for the place it stands in; a page that does not exist is a real
 * 404 and one that moved a real 301; one address always answers in one language; the site names its
 * pages in a sitemap; and nothing of it is offered to a search engine until it has an address of
 * its own.
 */
// One boot for the class: the tests only read the one project published in setUp.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PagesEngineIT extends IntegrationTest {

    private static final String PROJECT = "pages-engine-it";

    private static final String SITE = "/public/pages/" + PROJECT;

    private static final String ASSETS = "/public/web/" + PROJECT;

    private static final String ANONYMOUS_HOST = "localhost";

    /** The name of a product of the fixture that holds every character HTML gives a meaning. */
    private static final String ESCAPED_NAME = "&lt;b&gt;Tom &amp; &quot;Jerry&#39;s&quot;&lt;/b&gt; mug";

    @Autowired
    private ProjectDeployer projectDeployer;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @LocalServerPort
    private int port;

    private static boolean deployed;

    @BeforeEach
    void setUp() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg-BG");
        if (!deployed) {
            projectDeployer.deploy("PagesEngineIT/" + PROJECT);
            deployed = true;
        }
    }

    @AfterEach
    void restoreConfiguration() {
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
        Configuration.remove(DirigibleConfig.PAGES_SITES.getKey());
    }

    private void anonymously(Runnable requests) {
        restAssuredExecutor.execute(requests::run, ANONYMOUS_HOST);
    }

    private void giveTheSiteAnAddress() {
        Configuration.set(DirigibleConfig.PAGES_SITES.getKey(), PROJECT + "=https://shop.example.com");
    }

    @Test
    void a_page_reaches_anyone_as_complete_html_with_its_data() {
        anonymously(() -> {
            String body = given().when()
                                 .get(SITE + "/products")
                                 .then()
                                 .statusCode(200)
                                 .contentType(startsWith("text/html"))
                                 .header("Content-Language", "en")
                                 .header("Cache-Control", "no-cache")
                                 .header("ETag", startsWith("W/\""))
                                 .header("Set-Cookie", nullValue())
                                 .extract()
                                 .asString();

            assertTrue(body.startsWith("<!doctype html>\n<html lang=\"en\">"), body);
            assertTrue(body.contains("<title>Products - Demo Shop</title>"), body);
            assertTrue(body.contains("<meta name=\"description\" content=\"Every product of the demo shop.\" />"), body);
            // the layout's own title is replaced by the page's, not added to it
            assertEquals(1, occurrences(body, "<title>"), body);
            // every product is in the markup, with the helpers' output
            assertTrue(body.contains("<a href=\"" + SITE + "/product/blue-shirt\">Blue shirt</a>"), body);
            assertTrue(body.contains("<div x-h-card-description>A hat for the summer.</div>"), body);
            assertTrue(body.contains("<span>€24.90</span>"), body);
            assertTrue(body.contains("<article x-h-card data-position=\"3\">"), body);
            assertTrue(body.contains("<span x-h-badge data-variant=\"negative\">Sold out</span>"), body);
            assertEquals(1, occurrences(body, "Sold out"), body);
            // the default language's own catalog is read, and a text without one keeps its default
            assertTrue(body.contains("Fresh from the catalogue"), body);
            // the server fills the markup in and leaves its enhancement to the browser
            assertFalse(body.contains("data-slot"), body);
            assertFalse(body.contains("<!--ssr:"), body);
            assertFalse(body.contains("{{"), body);
            assertTrue(body.contains("<script defer src=\"/webjars/alpinejs/dist/cdn.min.js\"></script>"), body);
        });
    }

    @Test
    void a_value_is_escaped_for_the_place_it_stands_in() {
        anonymously(() -> {
            String list = given().when()
                                 .get(SITE + "/products")
                                 .then()
                                 .statusCode(200)
                                 .extract()
                                 .asString();
            // element text
            assertTrue(list.contains(">" + ESCAPED_NAME + "</a>"), list);
            assertFalse(list.contains("<b>Tom"), list);
            // structured data: JSON that cannot end its script element
            assertTrue(list.contains("\"\\u003cb\\u003eTom \\u0026 \\\"Jerry\\u0027s\\\"\\u003c/b\\u003e mug\""), list);

            String detail = given().when()
                                   .get(SITE + "/product/tom-and-jerry")
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .asString();
            // an attribute
            assertTrue(detail.contains("<meta property=\"og:title\" content=\"" + ESCAPED_NAME + "\" />"), detail);
            // a script literal inside an attribute: nothing in it can end the attribute or the literal
            assertTrue(detail.contains("x-data=\"{ quantity: 1, stock: 0, name: "
                    + "`\\u003cb\\u003eTom \\u0026 \\u0022Jerry\\u0027s\\u0022\\u003c/b\\u003e mug` }\""), detail);
            // markup the application vouches for is written as it is
            assertTrue(detail.contains("<section><p>Dishwasher safe.</p></section>"), detail);

            String search = given().queryParam("q", "<script>alert('x')</script>")
                                   .when()
                                   .get(SITE + "/search")
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .asString();
            assertFalse(search.contains("<script>alert("), search);
            assertTrue(search.contains("value=\"&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;\""), search);
            assertTrue(search.contains("Results for &lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;"), search);
        });
    }

    @Test
    void a_product_page_carries_its_route_variable_its_texts_and_its_dates() {
        String updated = LocalDate.ofInstant(Instant.parse("2026-10-15T12:00:00Z"), ZoneId.systemDefault())
                                  .toString();
        anonymously(() -> {
            String body = given().when()
                                 .get(SITE + "/product/straw-hat")
                                 .then()
                                 .statusCode(200)
                                 .extract()
                                 .asString();

            assertTrue(body.contains("<title>Straw hat - Demo Shop</title>"), body);
            assertTrue(body.contains("<h1 class=\"text-2xl font-semibold\">Straw hat</h1>"), body);
            assertTrue(body.contains("<span x-h-badge data-variant=\"warning\">Only 3 left</span>"), body);
            assertFalse(body.contains("In stock"), body);
            assertTrue(body.contains("x-data=\"{ quantity: 1, stock: 3, name: `Straw hat` }\""), body);
            assertTrue(body.contains("Updated " + updated), body);
            assertTrue(body.contains("<a x-h-breadcrumb-link href=\"" + SITE + "/products\">Products</a>"), body);
            assertTrue(body.contains("\"dateModified\":\"2026-10-15T12:00:00Z\""), body);
            assertTrue(body.contains("\"price\":15.00"), body);
        });
    }

    @Test
    void a_page_that_does_not_exist_is_a_real_not_found_with_the_sites_own_page() {
        anonymously(() -> {
            for (String path : List.of("/product/never-sold", "/nothing/here", "/products/")) {
                given().when()
                       .get(SITE + path)
                       .then()
                       .statusCode(404)
                       .contentType(startsWith("text/html"))
                       .header("X-Robots-Tag", "noindex")
                       .header("ETag", nullValue())
                       .body(allOf(containsString("data-status=\"404\""), containsString("Page not found"),
                               containsString("There is nothing at " + path + "."), containsString("Back to the shop")));
            }
            // a project without pages has no site, and so no page of its own to say so with
            given().when()
                   .get("/public/pages/no-such-project/")
                   .then()
                   .statusCode(404)
                   .header("X-Robots-Tag", "noindex")
                   .body(containsString("<h1>Not Found</h1>"));
        });
    }

    @Test
    void a_page_that_moved_is_a_real_redirect_and_one_removed_is_gone() {
        anonymously(() -> {
            given().redirects()
                   .follow(false)
                   .when()
                   .get(SITE + "/item/blue-shirt")
                   .then()
                   .statusCode(301)
                   .header("Location", SITE + "/product/blue-shirt")
                   .body(emptyString());

            given().when()
                   .get(SITE + "/clearance")
                   .then()
                   .statusCode(410)
                   .header("X-Robots-Tag", "noindex")
                   .body(containsString("data-status=\"410\""));
        });
    }

    @Test
    void a_page_that_fails_is_a_real_error_that_tells_the_visitor_nothing() {
        anonymously(() -> {
            for (String path : List.of("/broken", "/down")) {
                given().when()
                       .get(SITE + path)
                       .then()
                       .statusCode(500)
                       .contentType(startsWith("text/html"))
                       .header("Cache-Control", "no-store")
                       .header("X-Robots-Tag", "noindex")
                       .body(allOf(containsString("<h1>Internal Server Error</h1>"), not(containsString("productThatWasNeverHandedOver")),
                               not(containsString("internal-detail-not-for-visitors")), not(containsString("Exception")),
                               not(containsString("Demo Shop"))));
            }
        });
    }

    @Test
    void an_unchanged_page_asked_for_again_is_answered_without_its_body() {
        anonymously(() -> {
            String validator = given().when()
                                      .get(SITE + "/faq")
                                      .then()
                                      .statusCode(200)
                                      .extract()
                                      .header("ETag");

            given().header("If-None-Match", validator)
                   .when()
                   .get(SITE + "/faq")
                   .then()
                   .statusCode(304)
                   .body(emptyString());

            given().header("If-None-Match", "W/\"some-other-version\"")
                   .when()
                   .get(SITE + "/faq")
                   .then()
                   .statusCode(200)
                   .header("ETag", validator);

            given().when()
                   .head(SITE + "/faq")
                   .then()
                   .statusCode(200)
                   .contentType(startsWith("text/html"))
                   .header("ETag", validator)
                   .body(emptyString());
        });
    }

    @Test
    void one_address_answers_in_one_language_whoever_asks() {
        anonymously(() -> {
            // the visitor's own language does not change what an address answers
            given().header("Accept-Language", "bg-BG,bg;q=0.9")
                   .when()
                   .get(SITE + "/products")
                   .then()
                   .statusCode(200)
                   .header("Content-Language", "en")
                   .body(allOf(containsString("<html lang=\"en\">"), containsString("data-bound-language=\"en\">Products</h1>"),
                           containsString(">View</a>")));

            // the language is part of the address: the texts, the formats and the language the
            // application's own reads are translated in all follow it
            given().header("Accept-Language", "en")
                   .when()
                   .get(SITE + "/bg/products")
                   .then()
                   .statusCode(200)
                   .header("Content-Language", "bg-BG")
                   .body(allOf(containsString("<html lang=\"bg-BG\">"), containsString("data-bound-language=\"bg-BG\">Продукти</h1>"),
                           containsString("<title>Продукти - Демо магазин</title>"), containsString(">Виж</a>"), containsString("Изчерпан"),
                           containsString("<span>24,90"), containsString("Направо от каталога")));

            given().when()
                   .get(SITE + "/bg-BG/products")
                   .then()
                   .statusCode(200)
                   .header("Content-Language", "bg-BG");

            // a language the application does not have, or one spelled another way, is no page
            for (String language : List.of("de", "BG", "bg_BG")) {
                given().when()
                       .get(SITE + "/" + language + "/products")
                       .then()
                       .statusCode(404);
            }
        });
    }

    @Test
    void a_handler_decides_the_caching_and_the_indexing_of_its_page() {
        giveTheSiteAnAddress();
        anonymously(() -> {
            given().when()
                   .get(SITE + "/")
                   .then()
                   .statusCode(200)
                   .header("Cache-Control", "public, max-age=60")
                   .header("X-Robots-Tag", nullValue())
                   .body(allOf(containsString("Featured products"), containsString("Blue shirt"), containsString("Straw hat"),
                           not(containsString("mug"))));

            given().queryParam("q", "hat")
                   .when()
                   .get(SITE + "/search")
                   .then()
                   .statusCode(200)
                   .header("X-Robots-Tag", "noindex")
                   .body(allOf(containsString("<p data-result=\"straw-hat\">Straw hat</p>"),
                           not(containsString("data-result=\"blue-shirt\"")),
                           containsString("<meta name=\"robots\" content=\"noindex\" />"),
                           containsString("<link rel=\"canonical\" href=\"https://shop.example.com/search\" />")));
        });
    }

    @Test
    void the_root_of_the_site_is_its_home_page_with_or_without_the_slash() {
        anonymously(() -> {
            for (String root : List.of(SITE, SITE + "/")) {
                given().when()
                       .get(root)
                       .then()
                       .statusCode(200)
                       .body(containsString("Featured products"));
            }
        });
    }

    @Test
    void a_site_without_an_address_is_served_under_the_prefix_and_kept_out_of_search_engines() {
        String origin = "http://localhost:" + port;
        anonymously(() -> {
            given().when()
                   .get(SITE + "/products")
                   .then()
                   .statusCode(200)
                   .header("X-Robots-Tag", "noindex")
                   .body(allOf(containsString("<link rel=\"canonical\" href=\"" + origin + SITE + "/products\" />"),
                           containsString("<meta name=\"robots\" content=\"noindex\" />"), containsString("href=\"" + SITE + "/faq\""),
                           containsString("<link href=\"" + ASSETS + "/assets/css/site.css\" rel=\"stylesheet\" />")));

            given().when()
                   .get(SITE + "/robots.txt")
                   .then()
                   .statusCode(200)
                   .contentType(startsWith("text/plain"))
                   .body(equalTo("User-agent: *\nDisallow: /\n"));
        });
    }

    @Test
    void a_site_with_an_address_writes_its_links_for_it_and_is_offered_to_search_engines() {
        giveTheSiteAnAddress();
        anonymously(() -> {
            given().when()
                   .get(SITE + "/products")
                   .then()
                   .statusCode(200)
                   .header("X-Robots-Tag", nullValue())
                   .body(allOf(containsString("<link rel=\"canonical\" href=\"https://shop.example.com/products\" />"),
                           not(containsString("noindex")), containsString("<a href=\"/product/blue-shirt\">Blue shirt</a>"),
                           containsString("href=\"/faq\""), not(containsString(SITE)),
                           containsString("<link href=\"" + ASSETS + "/assets/css/site.css\" rel=\"stylesheet\" />")));

            given().redirects()
                   .follow(false)
                   .when()
                   .get(SITE + "/item/straw-hat")
                   .then()
                   .statusCode(301)
                   .header("Location", "/product/straw-hat");

            given().when()
                   .get(SITE + "/robots.txt")
                   .then()
                   .statusCode(200)
                   .body(equalTo("User-agent: *\nAllow: /\nSitemap: https://shop.example.com/sitemap.xml\n"));
        });
    }

    @Test
    void the_sitemap_names_the_pages_to_index_and_no_other() {
        giveTheSiteAnAddress();
        anonymously(() -> {
            String sitemap = given().when()
                                    .get(SITE + "/sitemap.xml")
                                    .then()
                                    .statusCode(200)
                                    .contentType(startsWith("application/xml"))
                                    .extract()
                                    .asString();

            assertEquals(
                    List.of("https://shop.example.com/", "https://shop.example.com/bg/products", "https://shop.example.com/faq",
                            "https://shop.example.com/product/blue-shirt", "https://shop.example.com/product/straw-hat",
                            "https://shop.example.com/product/tom-and-jerry", "https://shop.example.com/products"),
                    sitemap.lines()
                           .filter(line -> line.contains("<loc>"))
                           .map(line -> line.substring(line.indexOf("<loc>") + 5, line.indexOf("</loc>")))
                           .sorted()
                           .toList(),
                    sitemap);
            assertTrue(sitemap.contains("<loc>https://shop.example.com/product/blue-shirt</loc><lastmod>2026-11-02T12:00:00Z</lastmod>"),
                    sitemap);
        });
    }

    @Test
    void the_stylesheet_of_the_site_is_served_to_anyone_and_the_sources_of_its_pages_to_nobody() {
        // the project's access constraint is picked up on the verifier's own schedule
        await().atMost(60, TimeUnit.SECONDS)
               .pollInterval(1, TimeUnit.SECONDS)
               .untilAsserted(() -> anonymously(() -> given().when()
                                                             .get(ASSETS + "/assets/css/site.css")
                                                             .then()
                                                             .statusCode(200)
                                                             .body(containsString("pages-engine-it stylesheet"))));

        anonymously(() -> given().when()
                                 .get(ASSETS + "/pages/product.ssr.html")
                                 .then()
                                 .statusCode(403));
        restAssuredExecutor.execute(() -> {
            for (String source : List.of("/pages/product.ssr.html", "/pages/layout.ssr.html", "/pages/fragments/product-card.ssr.html",
                    "/pagesit/ProductPage.java")) {
                given().when()
                       .get("/services/web/" + PROJECT + source)
                       .then()
                       .statusCode(403)
                       .body(containsString("not web content"));
            }
        });
    }

    @Test
    void a_site_is_only_read() {
        anonymously(() -> {
            Response response = given().when()
                                       .post(SITE + "/products");
            assertTrue(response.statusCode() == 405 || response.statusCode() == 403, "POST answered " + response.statusCode());
        });
    }

    private static int occurrences(String text, String part) {
        int count = 0;
        for (int index = text.indexOf(part); index >= 0; index = text.indexOf(part, index + part.length())) {
            count++;
        }
        return count;
    }
}
