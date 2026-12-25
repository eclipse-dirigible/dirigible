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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.ApplicationLanguages;
import org.eclipse.dirigible.components.engine.pages.template.PageInfo;
import org.eclipse.dirigible.components.engine.pages.template.PageTemplates;
import org.eclipse.dirigible.components.engine.pages.template.RenderContext;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;
import org.eclipse.dirigible.sdk.pages.SitemapContributor;
import org.eclipse.dirigible.sdk.pages.SitemapEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Answers one request for a page of a site: finds the page, asks the application's handler for its
 * data, renders the page file with it, and turns whatever happens into an answer a browser and a
 * search engine both read correctly - a page that does not exist is a real 404, one that moved a
 * real redirect, one that failed a real 500, each with the site's own page when it has one.
 *
 * <p>
 * Nothing here throws for a request: an answer comes back for every one, and the failure behind a
 * 500 is logged with its cause and never shown to the visitor.
 */
@Component
class PageDispatcher {

    /** The path of a site's sitemap. */
    static final String SITEMAP = "/sitemap.xml";

    /** The path of a site's robots file. */
    static final String ROBOTS = "/robots.txt";

    private static final Logger LOGGER = LoggerFactory.getLogger(PageDispatcher.class);

    private static final String NOT_FOUND_PAGE = "pages/404.ssr.html";

    private static final String GONE_PAGE = "pages/410.ssr.html";

    private static final String ERROR_PAGE = "pages/500.ssr.html";

    /** How long a client waits while the pages are being replaced, which takes moments. */
    private static final int RETRY_AFTER_SECONDS = 5;

    /**
     * One request, as everything that answers it needs to know it.
     *
     * @param project the project whose site is asked
     * @param address where that site is reached
     * @param path the requested path, relative to the site
     * @param language the language of the page
     * @param loader the class loader the site's code runs with
     */
    private record Visit(String project, SiteAddress address, String path, String language, ClassLoader loader) {
    }

    private final PageRoutes routes;

    private final PageTemplates templates;

    private final PageCatalogs catalogs;

    private final SiteAddresses addresses;

    private final ReservedRoutes reservedRoutes;

    PageDispatcher(PageRoutes routes, PageTemplates templates, PageCatalogs catalogs, SiteAddresses addresses,
            ReservedRoutes reservedRoutes) {
        this.routes = routes;
        this.templates = templates;
        this.catalogs = catalogs;
        this.addresses = addresses;
        this.reservedRoutes = reservedRoutes;
    }

    /**
     * Answers a request.
     *
     * @param project the project whose site is asked
     * @param path the requested path, relative to the site
     * @param request the request
     * @param access who the request is served to; a secured answer is never indexed nor kept by a
     *        shared cache, and a secured site has no sitemap and no robots file. A public site has no
     *        page on a route an access constraint reserves for a role: it is answered as a page that
     *        does not exist, whoever asks
     * @return the answer
     */
    PageResponse dispatch(String project, PathContainer path, HttpServletRequest request, PageAccess access) {
        PageResponse response = dispatchOn(project, path, request, access);
        return access == PageAccess.SECURED ? response.privately() : response;
    }

    private PageResponse dispatchOn(String project, PathContainer path, HttpServletRequest request, PageAccess access) {
        List<PageRoute> site = routes.of(project);
        if (site.isEmpty()) {
            return routes.isInstalling() ? PageResponse.unavailable(RETRY_AFTER_SECONDS)
                    : PageResponse.page(404, builtIn(404), null, PageResponse.REVALIDATE, true);
        }
        SiteAddress address = addresses.of(project, request, access);
        String requested = path.value();
        if (access == PageAccess.PUBLIC && SITEMAP.equals(requested)) {
            return PageResponse.file(SitemapWriter.sitemap(address, publicEntries(project, sitemapEntries(site))), PageResponse.XML);
        }
        if (access == PageAccess.PUBLIC && ROBOTS.equals(requested)) {
            return PageResponse.file(SitemapWriter.robots(address), PageResponse.TEXT);
        }
        Optional<PageRoutes.Match> match = routes.match(project, path)
                                                 .filter(found -> access == PageAccess.SECURED || !reservedRoutes.reserves(project, path));
        Optional<String> language = match.flatMap(found -> PageLanguages.of(found.variables()));
        if (language.isEmpty()) {
            if (match.isEmpty() && routes.isInstalling()) {
                return PageResponse.unavailable(RETRY_AFTER_SECONDS);
            }
            Visit visit = new Visit(project, address, requested, ApplicationLanguages.defaultLanguage(), site.getFirst()
                                                                                                             .loader());
            return guarded(visit, () -> statusPage(visit, 404, Map.of(), NOT_FOUND_PAGE));
        }
        PageRoute route = match.get()
                               .route();
        Visit visit = new Visit(project, address, requested, language.get(), route.loader());
        PageRequest pageRequest = new PageRequest(requested, match.get()
                                                                  .variables(),
                queryOf(request), language.get());
        return guarded(visit, () -> answer(visit, route, route.handler()
                                                              .render(pageRequest)));
    }

    /** Runs the application's part of an answer; whatever it throws becomes the site's error page. */
    private PageResponse guarded(Visit visit, Supplier<PageResponse> work) {
        try {
            return PageInvocation.call(visit.loader(), visit.language(), work);
        } catch (RuntimeException e) {
            LOGGER.error("The page [{}] of project [{}] failed", LogSanitizer.sanitize(visit.path()),
                    LogSanitizer.sanitize(visit.project()), e);
            return failure(visit);
        }
    }

    private PageResponse answer(Visit visit, PageRoute route, PageResult result) {
        if (result == null) {
            throw new IllegalStateException("The page handler [" + route.fqn() + "] answered no result");
        }
        return switch (result.kind()) {
            case VIEW -> view(visit, result);
            case NOT_FOUND -> statusPage(visit, 404, result.model(), NOT_FOUND_PAGE);
            case GONE -> statusPage(visit, 410, result.model(), GONE_PAGE, NOT_FOUND_PAGE);
            case REDIRECT -> PageResponse.redirect(302, locationOf(visit, result.location()));
            case PERMANENT_REDIRECT -> PageResponse.redirect(301, locationOf(visit, result.location()));
        };
    }

    private PageResponse view(Visit visit, PageResult result) {
        String canonical = result.canonical() == null ? visit.path() : result.canonical();
        if (!canonical.startsWith("/")) {
            throw new IllegalArgumentException("The canonical address [" + canonical + "] must be a path of the site starting with [/]");
        }
        boolean indexable = result.indexable() && visit.address()
                                                       .configured();
        String body = render(visit, result.template(), result.model(), 200, canonical, indexable);
        String cacheControl = result.cacheControl() == null ? PageResponse.REVALIDATE : result.cacheControl();
        return PageResponse.page(200, body, visit.language(), cacheControl, !indexable);
    }

    /** The site's own page for a status - the first of the given files it has - else a plain one. */
    private PageResponse statusPage(Visit visit, int status, Map<String, Object> model, String... views) {
        for (String view : views) {
            if (templates.exists(visit.project(), view)) {
                return PageResponse.page(status, render(visit, view, model, status, visit.path(), false), visit.language(),
                        PageResponse.REVALIDATE, true);
            }
        }
        return PageResponse.page(status, builtIn(status), null, PageResponse.REVALIDATE, true);
    }

    /**
     * The answer to a request that failed. The site's error page is the application's code too, so its
     * own failure falls back to the plain page.
     */
    private PageResponse failure(Visit visit) {
        try {
            return PageInvocation.call(visit.loader(), visit.language(), () -> {
                PageResponse page = statusPage(visit, 500, Map.of(), ERROR_PAGE);
                return PageResponse.page(500, page.body(), page.language(), PageResponse.NEVER_STORED, true);
            });
        } catch (RuntimeException e) {
            LOGGER.error("The error page of project [{}] failed as well", LogSanitizer.sanitize(visit.project()), e);
            return PageResponse.page(500, builtIn(500), null, PageResponse.NEVER_STORED, true);
        }
    }

    private String render(Visit visit, String view, Map<String, Object> model, int status, String canonical, boolean indexable) {
        PageInfo page = new PageInfo(visit.path(), visit.address()
                                                        .address(canonical),
                visit.language(), ApplicationLanguages.get(), indexable, status);
        RenderContext context =
                new RenderContext(page, Locale.forLanguageTag(visit.language()), visit.address(), catalogs.messages(visit.language()));
        return templates.render(visit.project(), view, model, context);
    }

    private static String locationOf(Visit visit, String location) {
        if (location.startsWith("/")) {
            return visit.address()
                        .page(location);
        }
        if (location.startsWith("http://") || location.startsWith("https://")) {
            return location;
        }
        throw new IllegalArgumentException("The redirect target [" + location + "] is neither a path of the site nor an http(s) address");
    }

    /**
     * The pages a sitemap lists: every page whose route has no variable, and for the others whatever
     * the handler names. A handler that fails costs its own entries, not the sitemap.
     */
    private static List<SitemapEntry> sitemapEntries(List<PageRoute> site) {
        String language = ApplicationLanguages.defaultLanguage();
        List<SitemapEntry> entries = new ArrayList<>();
        for (PageRoute route : site) {
            if (route.handler() instanceof SitemapContributor contributor) {
                try {
                    List<SitemapEntry> contributed = PageInvocation.call(route.loader(), language, contributor::sitemapEntries);
                    entries.addAll(contributed == null ? List.of() : contributed);
                } catch (RuntimeException e) {
                    LOGGER.error("The sitemap entries of [{}] in project [{}] are left out: the handler failed", route.fqn(),
                            route.project(), e);
                }
            } else if (!route.pattern()
                             .hasPatternSyntax()) {
                entries.add(SitemapEntry.of(route.pattern()
                                                 .getPatternString()));
            }
        }
        if (entries.size() > SitemapWriter.MAX_ENTRIES) {
            LOGGER.warn("The site of project [{}] has [{}] sitemap entries; only the first [{}] are listed", site.getFirst()
                                                                                                                 .project(),
                    entries.size(), SitemapWriter.MAX_ENTRIES);
        }
        return entries;
    }

    /**
     * The entries of a public sitemap: the pages the public site serves, so none on a reserved route.
     * Only the entries a sitemap has room for are looked at.
     */
    private List<SitemapEntry> publicEntries(String project, List<SitemapEntry> entries) {
        return entries.stream()
                      .limit(SitemapWriter.MAX_ENTRIES)
                      .filter(entry -> isPublic(project, entry))
                      .toList();
    }

    /** An entry whose path cannot be read is left out: nothing says its page is public. */
    private boolean isPublic(String project, SitemapEntry entry) {
        try {
            return !reservedRoutes.reserves(project, PathContainer.parsePath(entry.path()));
        } catch (IllegalArgumentException e) {
            LOGGER.warn("The sitemap entry [{}] of project [{}] is left out: its path cannot be read", LogSanitizer.sanitize(entry.path()),
                    LogSanitizer.sanitize(project), e);
            return false;
        }
    }

    private static Map<String, List<String>> queryOf(HttpServletRequest request) {
        Map<String, List<String>> query = new LinkedHashMap<>();
        request.getParameterMap()
               .forEach((name, values) -> query.put(name, List.of(values)));
        return query;
    }

    /**
     * The page for a status of a site that has none of its own for it: the status, and nothing else.
     */
    private static String builtIn(int status) {
        String phrase = HttpStatus.valueOf(status)
                                  .getReasonPhrase();
        return "<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n<meta name=\"robots\" content=\"noindex\">\n<title>"
                + status + " " + phrase + "</title>\n</head>\n<body>\n<h1>" + phrase + "</h1>\n</body>\n</html>\n";
    }
}
