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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The language a request names in its {@code Accept-Language}; {@link EffectiveLanguage} is the one
 * that decides which language the work is in.
 */
public final class RequestLanguage {

    private static final Logger LOGGER = LoggerFactory.getLogger(RequestLanguage.class);

    /** The header a browser names its languages in. */
    public static final String HEADER = "Accept-Language";

    private RequestLanguage() {}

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
            // bg_BG is a spelling of bg-BG a configuration or a client may send (#9162)
            List<Locale.LanguageRange> ranges = Locale.LanguageRange.parse(header.replace('_', '-'));
            return ranges.isEmpty() ? Optional.empty()
                    : Optional.of(ranges.get(0)
                                        .getRange());
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Malformed Accept-Language header [{}] - ignoring it", LogSanitizer.sanitize(header), e);
            return Optional.empty();
        }
    }
}
