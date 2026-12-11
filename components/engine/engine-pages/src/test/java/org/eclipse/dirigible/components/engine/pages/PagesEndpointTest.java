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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.PathContainer;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PagesEndpointTest {

    private static final String PAGE = "<!doctype html><h1>Въпроси</h1>";

    private final PageDispatcher dispatcher = mock(PageDispatcher.class);

    private MockMvc mvc;

    @BeforeEach
    void createEndpoint() {
        mvc = MockMvcBuilders.standaloneSetup(new PagesEndpoint(dispatcher))
                             .build();
    }

    private void answer(PageResponse response) {
        when(dispatcher.dispatch(eq("shop"), any(PathContainer.class), any(), eq(PageAccess.PUBLIC))).thenReturn(response);
    }

    private String dispatchedPath() {
        ArgumentCaptor<PathContainer> path = ArgumentCaptor.forClass(PathContainer.class);
        verify(dispatcher).dispatch(eq("shop"), path.capture(), any(), eq(PageAccess.PUBLIC));
        return path.getValue()
                   .value();
    }

    @Test
    void aPageIsAnsweredAsHtmlWithItsLanguageItsCachingAndAValidator() throws Exception {
        answer(PageResponse.page(200, PAGE, "bg-BG", "no-cache", false));

        MockHttpServletResponse response = mvc.perform(get("/public/pages/shop/faq"))
                                              .andExpect(status().isOk())
                                              .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/html;charset=UTF-8"))
                                              .andExpect(header().string(HttpHeaders.CONTENT_LANGUAGE, "bg-BG"))
                                              .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"))
                                              .andExpect(header().doesNotExist("X-Robots-Tag"))
                                              .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                                              .andReturn()
                                              .getResponse();

        assertEquals(PAGE, response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(response.getHeader(HttpHeaders.ETAG)
                           .matches("W/\"[A-Za-z0-9_-]{43}\""),
                response.getHeader(HttpHeaders.ETAG));
    }

    @Test
    void anUnchangedPageAskedForAgainIsAnsweredWithoutItsBody() throws Exception {
        answer(PageResponse.page(200, PAGE, "en", "no-cache", false));
        String validator = mvc.perform(get("/public/pages/shop/faq"))
                              .andReturn()
                              .getResponse()
                              .getHeader(HttpHeaders.ETAG);

        mvc.perform(get("/public/pages/shop/faq").header(HttpHeaders.IF_NONE_MATCH, validator))
           .andExpect(status().isNotModified())
           .andExpect(content().string(""));

        mvc.perform(get("/public/pages/shop/faq").header(HttpHeaders.IF_NONE_MATCH, "W/\"another-version\""))
           .andExpect(status().isOk())
           .andExpect(content().string(PAGE));
    }

    @Test
    void theValidatorFollowsTheContentOfThePage() throws Exception {
        answer(PageResponse.page(200, PAGE, "en", "no-cache", false));
        String first = mvc.perform(get("/public/pages/shop/faq"))
                          .andReturn()
                          .getResponse()
                          .getHeader(HttpHeaders.ETAG);
        String again = mvc.perform(get("/public/pages/shop/faq"))
                          .andReturn()
                          .getResponse()
                          .getHeader(HttpHeaders.ETAG);
        answer(PageResponse.page(200, PAGE + "<p>new</p>", "en", "no-cache", false));
        String changed = mvc.perform(get("/public/pages/shop/faq"))
                            .andReturn()
                            .getResponse()
                            .getHeader(HttpHeaders.ETAG);

        assertEquals(first, again);
        assertNotEquals(first, changed);
    }

    @Test
    void aHeadRequestIsAnsweredWithTheHeadersOfThePage() throws Exception {
        answer(PageResponse.page(200, PAGE, "en", "no-cache", false));
        String validator = mvc.perform(get("/public/pages/shop/faq"))
                              .andReturn()
                              .getResponse()
                              .getHeader(HttpHeaders.ETAG);

        // The servlet container is what leaves the body of a HEAD answer out; the integration test
        // asserts that against the real one.
        mvc.perform(head("/public/pages/shop/faq"))
           .andExpect(status().isOk())
           .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/html;charset=UTF-8"))
           .andExpect(header().string(HttpHeaders.ETAG, validator));
    }

    @Test
    void aPageKeptOutOfSearchEnginesSaysSoInAHeader() throws Exception {
        answer(PageResponse.page(200, PAGE, "en", "no-cache", true));

        mvc.perform(get("/public/pages/shop/search"))
           .andExpect(status().isOk())
           .andExpect(header().string("X-Robots-Tag", "noindex"));
    }

    @Test
    void aRedirectCarriesItsTargetAndNoValidator() throws Exception {
        answer(PageResponse.redirect(301, "/products"));

        mvc.perform(get("/public/pages/shop/old-products"))
           .andExpect(status().isMovedPermanently())
           .andExpect(header().string(HttpHeaders.LOCATION, "/products"))
           .andExpect(header().doesNotExist(HttpHeaders.ETAG))
           .andExpect(header().doesNotExist(HttpHeaders.CACHE_CONTROL));
    }

    @Test
    void aStatusPageKeepsItsStatusAndHasNoValidator() throws Exception {
        answer(PageResponse.page(404, "<h1>No such page</h1>", "en", "no-cache", true));

        mvc.perform(get("/public/pages/shop/nothing"))
           .andExpect(status().isNotFound())
           .andExpect(content().string("<h1>No such page</h1>"))
           .andExpect(header().string("X-Robots-Tag", "noindex"))
           .andExpect(header().doesNotExist(HttpHeaders.ETAG));

        answer(PageResponse.page(500, "<h1>Sorry</h1>", null, "no-store", true));
        mvc.perform(get("/public/pages/shop/broken"))
           .andExpect(status().isInternalServerError())
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
           .andExpect(header().doesNotExist(HttpHeaders.CONTENT_LANGUAGE));
    }

    @Test
    void whileThePagesAreBeingReplacedTheClientIsToldWhenToAskAgain() throws Exception {
        answer(PageResponse.unavailable(5));

        mvc.perform(get("/public/pages/shop/products"))
           .andExpect(status().isServiceUnavailable())
           .andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"));
    }

    @Test
    void theSitemapAndTheRobotsFileKeepTheirContentTypes() throws Exception {
        answer(PageResponse.file("<urlset/>", PageResponse.XML));
        mvc.perform(get("/public/pages/shop/sitemap.xml"))
           .andExpect(status().isOk())
           .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/xml;charset=UTF-8"))
           .andExpect(content().string("<urlset/>"));

        answer(PageResponse.file("User-agent: *\n", PageResponse.TEXT));
        mvc.perform(get("/public/pages/shop/robots.txt"))
           .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/plain;charset=UTF-8"))
           .andExpect(content().string("User-agent: *\n"));
    }

    @Test
    void thePathOfTheSiteIsWhatFollowsTheProject() throws Exception {
        answer(PageResponse.page(200, PAGE, "en", "no-cache", false));

        mvc.perform(get("/public/pages/shop/product/blue-shirt"));

        assertEquals("/product/blue-shirt", dispatchedPath());
    }

    @Test
    void theRootOfASiteIsAskedForWithOrWithoutItsSlash() throws Exception {
        answer(PageResponse.page(200, PAGE, "en", "no-cache", false));

        mvc.perform(get("/public/pages/shop"))
           .andExpect(status().isOk());
        assertEquals("/", dispatchedPath());
    }

    @Test
    void theRootOfASiteWithItsSlashIsTheSameRoot() throws Exception {
        answer(PageResponse.page(200, PAGE, "en", "no-cache", false));

        mvc.perform(get("/public/pages/shop/"))
           .andExpect(status().isOk());
        assertEquals("/", dispatchedPath());
    }

    @Test
    void thePathReachesTheSiteAsTheClientSentItSoItIsDecodedOnce() throws Exception {
        answer(PageResponse.page(200, PAGE, "en", "no-cache", false));

        mvc.perform(get(URI.create("/public/pages/shop/product/50%25%20off")));

        ArgumentCaptor<PathContainer> path = ArgumentCaptor.forClass(PathContainer.class);
        verify(dispatcher).dispatch(eq("shop"), path.capture(), any(), eq(PageAccess.PUBLIC));
        assertEquals("/product/50%25%20off", path.getValue()
                                                 .value());
        assertEquals("50% off", ((PathContainer.PathSegment) path.getValue()
                                                                 .elements()
                                                                 .get(3)).valueToMatch());
    }

    @Test
    void onlyReadingIsAnswered() throws Exception {
        mvc.perform(post("/public/pages/shop/products"))
           .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void aSecuredPageIsDispatchedAsSecuredWithItsSitePath() throws Exception {
        when(dispatcher.dispatch(eq("shop"), any(PathContainer.class), any(), eq(PageAccess.SECURED))).thenReturn(
                PageResponse.page(200, PAGE, "bg-BG", "private, no-cache", true));

        mvc.perform(get("/services/pages/shop/account/orders"))
           .andExpect(status().isOk())
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-cache"))
           .andExpect(header().string("X-Robots-Tag", "noindex"));

        ArgumentCaptor<PathContainer> path = ArgumentCaptor.forClass(PathContainer.class);
        verify(dispatcher).dispatch(eq("shop"), path.capture(), any(), eq(PageAccess.SECURED));
        assertEquals("/account/orders", path.getValue()
                                            .value());
    }
}
