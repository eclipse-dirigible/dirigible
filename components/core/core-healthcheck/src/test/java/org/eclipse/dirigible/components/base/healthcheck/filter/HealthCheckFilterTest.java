/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.healthcheck.filter;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.dirigible.components.base.readiness.PlatformReadiness;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * The boot-only traffic gate (#6448).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class HealthCheckFilterTest {

    private static final String APP_PATH = "/services/web/myapp/index.html";

    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpServletResponse response;

    @Mock
    private FilterChain chain;

    private final HealthCheckFilter filter = new HealthCheckFilter();

    @BeforeEach
    void resetReadiness() {
        PlatformReadiness.getInstance()
                         .reset();
    }

    @AfterEach
    void releaseTheGate() {
        // The singleton outlives the test - leave it open so unrelated tests are unaffected.
        PlatformReadiness.getInstance()
                         .passCompleted(0);
    }

    @Test
    void aBootedInstancePassesEverythingThrough() throws Exception {
        PlatformReadiness.getInstance()
                         .passCompleted(0);
        givenServletPath(APP_PATH);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        verify(response, never()).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
    }

    @Test
    void anApiClientIsRefusedWithARetryableUnavailableDuringBoot() throws Exception {
        givenServletPath(APP_PATH);
        when(request.getHeader("Accept")).thenReturn("application/json");

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(request, response);
        verify(response).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        verify(response).setHeader("Retry-After", "5");
    }

    @Test
    void aBrowserIsSentToTheBusyPageDuringBoot() throws Exception {
        givenServletPath(APP_PATH);
        when(request.getHeader("Accept")).thenReturn("text/html,application/xhtml+xml");

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(request, response);
        verify(response).sendRedirect("/index-busy.html");
        verify(response, never()).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
    }

    /**
     * A page of a server-rendered site is read by search engines: a crawler follows the redirect to the
     * busy page and would keep it under the site's address, so it is told to come back instead.
     */
    @Test
    void aPageOfAServerRenderedSiteIsNeverRedirectedDuringBoot() throws Exception {
        givenServletPath("/public/pages/shop/product/blue-shirt");
        when(request.getHeader("Accept")).thenReturn("text/html,application/xhtml+xml");

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(request, response);
        verify(response, never()).sendRedirect(anyString());
        verify(response).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        verify(response).setHeader("Retry-After", "5");
    }

    /**
     * A public file of a site is held by a CDN: a redirect to the busy page cached in place of a
     * leaflet would be served to every visitor, so it is told to come back instead.
     */
    @Test
    void aPublicFileOfASiteIsNeverRedirectedDuringBoot() throws Exception {
        givenServletPath("/public/files/shop/shop/leaflets/spring.pdf");
        when(request.getHeader("Accept")).thenReturn("text/html,application/xhtml+xml");

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(request, response);
        verify(response, never()).sendRedirect(anyString());
        verify(response).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        verify(response).setHeader("Retry-After", "5");
    }

    /**
     * The IDE, authentication, the actuator and the platform's own status surfaces have to answer while
     * the instance boots - that is how an operator finds out what it is waiting for.
     */
    @Test
    void thePathsNeededToDiagnoseBootAreNeverGated() throws Exception {
        assertServedDuringBoot("/services/web/shell-ide/index.html", "/services/core/readiness", "/services/core/healthcheck/status",
                "/actuator/health/readiness", "/login", "/webjars/alpinejs/dist/cdn.min.js",
                "/services/web/platform-core/ui/styles/fonts.css", "/index-busy.html");
    }

    /**
     * The busy page and the IDE shell cannot start without the branding script, and the shell also
     * reads its bootstrap and theme from these paths - refused, the busy page never polled the health
     * status and stayed on screen after the boot (#8142).
     */
    @Test
    void theBrandingShellBootstrapAndThemesAreNeverGated() throws Exception {
        assertServedDuringBoot("/services/js/platform-branding/branding.js", "/public/js/platform-branding/branding.js",
                "/services/web/platform-branding/images/favicon.ico", "/services/platform/branding.js",
                "/services/platform/extensions/shells", "/services/platform/extensions/modules/view-welcome/configs/welcome.json",
                "/services/platform/user-name", "/services/platform/languages", "/services/web/theme-high-contrast/css/contrast-dark.css");
    }

    private void assertServedDuringBoot(String... paths) throws Exception {
        for (String path : paths) {
            FilterChain freshChain = org.mockito.Mockito.mock(FilterChain.class);
            HttpServletRequest freshRequest = org.mockito.Mockito.mock(HttpServletRequest.class);
            when(freshRequest.getPathInfo()).thenReturn(null);
            when(freshRequest.getServletPath()).thenReturn(path);

            filter.doFilter(freshRequest, response, freshChain);

            verify(freshChain, org.mockito.Mockito.description(path + " must be served during boot")).doFilter(freshRequest, response);
        }
        verify(response, never()).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        verify(response, never()).sendRedirect(anyString());
    }

    private void givenServletPath(String path) {
        when(request.getPathInfo()).thenReturn(null);
        when(request.getServletPath()).thenReturn(path);
    }
}
