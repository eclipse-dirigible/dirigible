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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.PathContainer;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.ServletRequestPathUtils;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The public end of the server-rendered sites: {@code GET /public/pages/<project>/<path>}, answered
 * without a user. A page comes back as complete HTML, its data filled in on the server, so a search
 * engine indexes what a visitor sees; the scripts the page loads only enhance that markup.
 *
 * <p>
 * It answers GET and HEAD and nothing else, sets no cookie and reads no session. A page carries a
 * validator of its content, so a browser or a cache in front that asks again for an unchanged page
 * is answered 304 without a body.
 */
@RestController
class PagesEndpoint {

    private static final String PUBLIC_PAGES = "/" + BaseEndpoint.PREFIX_ENDPOINT_PUBLIC + "pages";

    private static final String SECURED_PAGES = "/" + BaseEndpoint.PREFIX_ENDPOINT_SECURED + "pages";

    /**
     * How many elements of the request path stand before a site's own path: the three segments
     * {@code public} (or {@code services}), {@code pages} and the project, each with the separator
     * before it.
     */
    private static final int SITE_PATH_START = 6;

    private static final String ROBOTS_TAG = "X-Robots-Tag";

    private static final String NO_INDEX = "noindex";

    private static final int OK = 200;

    private final PageDispatcher dispatcher;

    PagesEndpoint(PageDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    /**
     * Serves a page of a project's site to anyone. A route the project's {@code .access} constraints
     * reserve for a role is not among them: no one is asked who they are here, so it is answered as a
     * page the site does not have, also to a caller who sent credentials.
     *
     * @param project the project
     * @param request the request
     * @return the page, or the answer that stands for it: a redirect, the site's not-found page, its
     *         error page
     */
    @GetMapping({PUBLIC_PAGES + "/{project}", PUBLIC_PAGES + "/{project}/{*path}"})
    ResponseEntity<byte[]> page(@PathVariable("project") String project, HttpServletRequest request) {
        return written(dispatcher.dispatch(project, sitePathOf(request), request, PageAccess.PUBLIC));
    }

    /**
     * Serves a page of a project's site to a signed-in user. The security chain has required the
     * sign-in, and the project's {@code .access} constraints the roles, before this runs.
     *
     * @param project the project
     * @param request the request
     * @return the page, or the answer that stands for it
     */
    @GetMapping({SECURED_PAGES + "/{project}", SECURED_PAGES + "/{project}/{*path}"})
    ResponseEntity<byte[]> securedPage(@PathVariable("project") String project, HttpServletRequest request) {
        return written(dispatcher.dispatch(project, sitePathOf(request), request, PageAccess.SECURED));
    }

    private static ResponseEntity<byte[]> written(PageResponse response) {
        byte[] body = response.body()
                              .getBytes(StandardCharsets.UTF_8);
        ResponseEntity.BodyBuilder answer = ResponseEntity.status(response.status())
                                                          .header(HttpHeaders.CONTENT_TYPE, response.contentType());
        if (response.language() != null) {
            answer.header(HttpHeaders.CONTENT_LANGUAGE, response.language());
        }
        if (response.cacheControl() != null) {
            answer.header(HttpHeaders.CACHE_CONTROL, response.cacheControl());
        }
        if (response.location() != null) {
            answer.header(HttpHeaders.LOCATION, response.location());
        }
        if (response.noIndex()) {
            answer.header(ROBOTS_TAG, NO_INDEX);
        }
        if (response.retryAfterSeconds() > 0) {
            answer.header(HttpHeaders.RETRY_AFTER, Integer.toString(response.retryAfterSeconds()));
        }
        if (response.status() == OK) {
            answer.eTag(validatorOf(body));
        }
        return answer.body(body);
    }

    /**
     * The path of the request relative to the site, as the client sent it. It is cut from the parsed
     * request path, not read from the mapping's variable: that one is decoded already, and matching a
     * route would decode it a second time.
     */
    private static PathContainer sitePathOf(HttpServletRequest request) {
        PathContainer path = (ServletRequestPathUtils.hasParsedRequestPath(request) ? ServletRequestPathUtils.getParsedRequestPath(request)
                : ServletRequestPathUtils.parseAndCache(request)).pathWithinApplication();
        return path.elements()
                   .size() > SITE_PATH_START ? path.subPath(SITE_PATH_START) : PathContainer.parsePath("/");
    }

    /** A weak validator: the same page content always gives the same one. */
    private static String validatorOf(byte[] body) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                                         .digest(body);
            return "W/\"" + Base64.getUrlEncoder()
                                  .withoutPadding()
                                  .encodeToString(digest)
                    + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }
}
