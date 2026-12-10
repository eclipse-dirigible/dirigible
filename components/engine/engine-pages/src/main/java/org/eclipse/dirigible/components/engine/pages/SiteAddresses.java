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

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.sdk.core.Configurations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Answers where the site of a project is reached, from {@code DIRIGIBLE_PAGES_SITES}: a list of
 * {@code <project>=<public address>}, e.g. {@code shop=https://shop.example.com}. The key is
 * tenant-overridable and read on every request, so each tenant's shop has its own domain.
 *
 * <p>
 * A site with an address is one a reverse proxy maps onto the platform's prefix: its links are
 * written relative to that address and it is offered to search engines. A site without one is still
 * served, under the platform's prefix, with links that work there - and marked as not to be
 * indexed, so the address of a development or staging instance never reaches a search result.
 *
 * <p>
 * A site reached under the secured prefix has no public address: it is always served there, with
 * links and assets that stay under that prefix.
 *
 * <p>
 * The forwarding headers of a proxy are not read here. The servlet container honours them when the
 * operator configures it to, and the configured address makes them unnecessary.
 */
@Component
class SiteAddresses {

    private static final Logger LOGGER = LoggerFactory.getLogger(SiteAddresses.class);

    /** The unusable configured values already reported, so each is reported once. */
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    /**
     * The address of a project's site.
     *
     * @param project the project
     * @param request the request being served, the last resort for the site's origin
     * @param access who the request is served to
     * @return the address
     */
    SiteAddress of(String project, HttpServletRequest request, PageAccess access) {
        if (access == PageAccess.SECURED) {
            return new SiteAddress(project, originOf(request), PageAccess.SECURED.pagesPrefix() + project, false, PageAccess.SECURED);
        }
        for (String entry : DirigibleConfig.PAGES_SITES.getListValue()) {
            int separator = entry.indexOf('=');
            if (separator > 0 && project.equals(entry.substring(0, separator)
                                                     .strip())) {
                Optional<SiteAddress> configured = parse(project, entry.substring(separator + 1)
                                                                       .strip());
                if (configured.isPresent()) {
                    return configured.get();
                }
            }
        }
        return new SiteAddress(project, originOf(request), PageAccess.PUBLIC.pagesPrefix() + project, false, PageAccess.PUBLIC);
    }

    private Optional<SiteAddress> parse(String project, String value) {
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme() == null ? ""
                    : uri.getScheme()
                         .toLowerCase(Locale.ROOT);
            if (uri.getRawAuthority() != null && ("http".equals(scheme) || "https".equals(scheme))) {
                return Optional.of(new SiteAddress(project, scheme + "://" + uri.getRawAuthority(),
                        withoutTrailingSlashes(uri.getRawPath() == null ? "" : uri.getRawPath()), true, PageAccess.PUBLIC));
            }
        } catch (URISyntaxException e) {
            LOGGER.debug("The address configured for the site of [{}] cannot be read", LogSanitizer.sanitize(project), e);
        }
        if (reported.add(project + "=" + value)) {
            LOGGER.warn("{} gives the site of [{}] the address [{}], which is not an http(s) address; the site is served without one",
                    DirigibleConfig.PAGES_SITES.getKey(), LogSanitizer.sanitize(project), LogSanitizer.sanitize(value));
        }
        return Optional.empty();
    }

    /**
     * The origin of a site without an address: the application's configured one, else the one the
     * request came to.
     */
    private static String originOf(HttpServletRequest request) {
        String configured = Configurations.appBaseUrl();
        if (!configured.isBlank()) {
            return configured;
        }
        String scheme = request.getScheme();
        int port = request.getServerPort();
        boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
        return scheme + "://" + request.getServerName() + (defaultPort ? "" : ":" + port);
    }

    private static String withoutTrailingSlashes(String path) {
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') {
            end--;
        }
        return path.substring(0, end);
    }
}
