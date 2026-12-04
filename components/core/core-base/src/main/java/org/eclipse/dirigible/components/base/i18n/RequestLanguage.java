/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.i18n;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The language a request is answered in: the thread-bound one ({@link ThreadLanguage}), else the
 * first range of the request's {@code Accept-Language}.
 */
public final class RequestLanguage {

    private static final Logger LOGGER = LoggerFactory.getLogger(RequestLanguage.class);

    /** The header a browser names its languages in. */
    public static final String HEADER = "Accept-Language";

    /** The range of a request that names no language. */
    private static final String ANY_LANGUAGE = "*";

    private RequestLanguage() {}

    /**
     * The language to answer a request in.
     *
     * @param request the request
     * @return the language, or empty when neither the thread nor the request names one
     */
    public static Optional<String> of(HttpServletRequest request) {
        Optional<String> bound = ThreadLanguage.get();
        if (bound.isPresent()) {
            return bound;
        }
        return firstRange(request.getHeader(HEADER)).filter(range -> !ANY_LANGUAGE.equals(range));
    }

    /**
     * The first language range of an {@code Accept-Language} value. The header is client-controlled: a
     * malformed value degrades to "no language preference", never to a failed request.
     *
     * @param header the header's value, may be {@code null}
     * @return the first range ({@code *} when the value names any), or empty for none or a malformed
     *         value
     */
    public static Optional<String> firstRange(String header) {
        if (header == null || header.isBlank()) {
            return Optional.empty();
        }
        try {
            List<Locale.LanguageRange> ranges = Locale.LanguageRange.parse(header);
            return ranges.isEmpty() ? Optional.empty()
                    : Optional.of(ranges.get(0)
                                        .getRange());
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Malformed Accept-Language header [{}] - ignoring it", LogSanitizer.sanitize(header), e);
            return Optional.empty();
        }
    }
}
