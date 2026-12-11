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

/**
 * The answer to a request for a page, before it is written as HTTP.
 *
 * @param status the HTTP status
 * @param body the body, empty for an answer without one
 * @param contentType the content type of the body
 * @param language the language of the body, {@code null} when it has none
 * @param cacheControl the {@code Cache-Control} of the answer, {@code null} for none of its own
 * @param location where a redirect leads, {@code null} for every other answer
 * @param noIndex whether search engines are told to keep the answer out
 * @param retryAfterSeconds after how many seconds the request is worth repeating, 0 when that does
 *        not apply
 */
record PageResponse(int status, String body, String contentType, String language, String cacheControl, String location, boolean noIndex,
        int retryAfterSeconds) {

    static final String HTML = "text/html;charset=UTF-8";

    static final String XML = "application/xml;charset=UTF-8";

    static final String TEXT = "text/plain;charset=UTF-8";

    /** A cache may keep the answer and asks whether it changed before every use. */
    static final String REVALIDATE = "no-cache";

    /** The answer is kept nowhere. */
    static final String NEVER_STORED = "no-store";

    /**
     * A page.
     *
     * @param status the HTTP status
     * @param body the page
     * @param language the language of the page
     * @param cacheControl the {@code Cache-Control} of the answer
     * @param noIndex whether search engines are told to keep the page out
     * @return the answer
     */
    static PageResponse page(int status, String body, String language, String cacheControl, boolean noIndex) {
        return new PageResponse(status, body, HTML, language, cacheControl, null, noIndex, 0);
    }

    /**
     * A file the engine writes itself: the sitemap, the robots file.
     *
     * @param body the file
     * @param contentType its content type
     * @return the answer
     */
    static PageResponse file(String body, String contentType) {
        return new PageResponse(200, body, contentType, null, REVALIDATE, null, false, 0);
    }

    /**
     * A redirect.
     *
     * @param status 301 or 302
     * @param location where it leads
     * @return the answer
     */
    static PageResponse redirect(int status, String location) {
        return new PageResponse(status, "", HTML, null, null, location, false, 0);
    }

    /**
     * The pages are being replaced: the request is worth repeating shortly.
     *
     * @param retryAfterSeconds after how many seconds
     * @return the answer
     */
    static PageResponse unavailable(int retryAfterSeconds) {
        return new PageResponse(503, "", HTML, null, NEVER_STORED, null, true, retryAfterSeconds);
    }

    /**
     * This answer as it is sent to a signed-in user: never kept by a shared cache and never indexed.
     *
     * @return the answer
     */
    PageResponse privately() {
        return new PageResponse(status, body, contentType, language, PageAccess.privately(cacheControl), location, true, retryAfterSeconds);
    }
}
